// spec/app/workflows/approvals.md, "A tap reads the approval it names again from the agent, whatever the phone believed"
package ai.alphacompute.alphaphone;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.eliza.plugins.notifications.HostNoticePoster;
import ai.eliza.plugins.notifications.NoticeCoordinator;
import ai.eliza.plugins.notifications.NoticeDelivery;
import ai.eliza.plugins.notifications.NoticeRoutes;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;

final class AlphaWorkflowPoster extends HostNoticePoster {
 private final Context context;
 private final String caller;
 private final NoticeRoutes routes;
 private final NoticeCoordinator.Check ready;

 AlphaWorkflowPoster(Context context, String caller, NoticeRoutes routes, NoticeCoordinator.Check ready) {
  super(context, AlphaNotificationsPlugin.POSTER, routes::token);
  this.context = context;
  this.caller = caller;
  this.routes = routes;
  this.ready = ready;
  AlphaNotificationChannels.groupExisting(context, AlphaNotificationChannels.STEPS, AlphaNotificationChannels.APPROVALS);
 }

 static Intent launch(Intent target, String caller, String token, boolean ask) {
  if (target == null || target.getComponent() == null || !AlphaWorkflowNotices.caller(caller)
    || !caller.equals(target.getComponent().getPackageName()) || token == null || !token.matches("[a-f0-9-]{36}")) {
   throw new SecurityException("Workflows target unavailable");
  }
  return new Intent(ask ? AlphaIpcContract.WORKFLOW_NOTICE_ASK : AlphaIpcContract.WORKFLOW_NOTICE_OPEN)
    .setComponent(target.getComponent()).setData(Uri.parse(AlphaIpcContract.WORKFLOW_NOTICE_PREFIX + token))
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
 }

 private PendingIntent tap(String token, boolean ask, int flags) {
  Intent launch = context.getPackageManager().getLaunchIntentForPackage(caller);
  return PendingIntent.getActivity(context, 0, launch(launch, caller, token, ask), PendingIntent.FLAG_IMMUTABLE | flags);
 }

 private void publish(String id, String title, String body, long timeout, boolean quiet) throws Exception {
  boolean approval = NoticeDelivery.approvalId(id);
  if (!(approval ? approvalsAllowed() : allowed()) || !AlphaIpcContract.hasCoreSignature(context, caller)) {
   throw new SecurityException("Workflows notices are unavailable");
  }
  String token = routes.token(id);
  PendingIntent open = tap(token, false, PendingIntent.FLAG_UPDATE_CURRENT);
  var builder = approval ? approval(title, body, timeout, open) : step(title, body, open);
  if (id.startsWith("result-")) builder.addAction(question(tap(token, true, PendingIntent.FLAG_UPDATE_CURRENT)));
  if (quiet) builder.setGroup(AlphaNotificationsPlugin.QUIET_APPROVALS).setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY);
  Notification notice = builder.build();
  ready.run();
  context.getSystemService(NotificationManager.class).notify(AlphaNotificationsPlugin.WORKFLOW_TAG + id, 0, notice);
  for (int attempt = 0; attempt < 100 && !shown(id); attempt++) {
   try { Thread.sleep(20); }
   catch (InterruptedException stopped) { Thread.currentThread().interrupt(); return; }
  }
 }

 @Override public void post(String id, String title, String body) throws Exception {
  publish(id, title, body, 0, false);
 }

 @Override public void postApproval(String id, String title, String body, long timeout) throws Exception {
  publish(id, title, body, timeout, false);
 }

 @Override public void postApprovalQuiet(String id, String title, String body, long timeout) throws Exception {
  publish(id, title, body, timeout, true);
 }

 @Override public void cancel(String id) {
  context.getSystemService(NotificationManager.class).cancel(AlphaNotificationsPlugin.WORKFLOW_TAG + id, 0);
  if (context.getPackageManager().getLaunchIntentForPackage(caller) == null) return;
  try {
   String token = routes.token(id);
   if (token == null) return;
   PendingIntent open = tap(token, false, PendingIntent.FLAG_NO_CREATE);
   if (open != null) open.cancel();
   if (id.startsWith("result-")) {
    PendingIntent ask = tap(token, true, PendingIntent.FLAG_NO_CREATE);
    if (ask != null) ask.cancel();
   }
  } catch (Exception failure) {
   throw new IllegalStateException("Workflow notice retirement failed", failure);
  }
 }
}
