// spec/app/notices/index.md
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.eliza.plugins.notifications.NativeNotificationChannels;
import ai.eliza.plugins.notifications.NativeNotificationProjector;
import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationChannelGroup;
import android.app.NotificationManager;
import android.content.Context;
import java.util.Set;
import java.util.UUID;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

/** Verifies eliza-agent status channel defaults, Android 13+ blockability, and non-agent channel isolation. */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public class AlphaNotificationChannelsTest {
 @Test public void freshAgentStatusChannelIsQuietBlockableAndSecretOnLockscreen() {
  NotificationChannel raw = new NotificationChannel(
   AlphaNotificationChannels.AGENT_STATUS_CHANNEL,
   "Alpha assistant",
   NotificationManager.IMPORTANCE_LOW
  );
  NotificationChannel configured = AlphaNotificationChannels.configureAgentStatusChannel(raw);
  assertEquals(NotificationManager.IMPORTANCE_MIN, configured.getImportance());
  assertFalse(configured.canShowBadge());
  assertEquals(Notification.VISIBILITY_SECRET, configured.getLockscreenVisibility());
  assertTrue(configured.isBlockable());
 }

 @Test public void normalizedChannelUnlocksExistingAgentStatusChannelAndBecomesIdempotent() {
  Context context = RuntimeEnvironment.getApplication();
  AlphaNotificationChannels.Row agentRow = AlphaNotificationChannels.ROWS[0];

  NotificationChannel lockedLow = new NotificationChannel(
   AlphaNotificationChannels.AGENT_STATUS_CHANNEL,
   "Alpha assistant",
   NotificationManager.IMPORTANCE_LOW
  );
  lockedLow.setBlockable(false);
  lockedLow.setGroup(AlphaNotificationChannels.ASSISTANT);

  NotificationChannel upgraded = AlphaNotificationChannels.normalizedChannel(context, agentRow, lockedLow);
  assertNotNull(upgraded);
  assertEquals("Alpha assistant", upgraded.getName().toString());
  assertEquals(AlphaNotificationChannels.ASSISTANT, upgraded.getGroup());
  assertEquals(NotificationManager.IMPORTANCE_MIN, upgraded.getImportance());
  assertFalse(upgraded.canShowBadge());
  assertEquals(Notification.VISIBILITY_SECRET, upgraded.getLockscreenVisibility());
  assertTrue(upgraded.isBlockable());

  assertNull(AlphaNotificationChannels.normalizedChannel(context, agentRow, upgraded));

  NotificationChannel lockedMuted = new NotificationChannel(
   AlphaNotificationChannels.AGENT_STATUS_CHANNEL,
   "Alpha assistant",
   NotificationManager.IMPORTANCE_NONE
  );
  lockedMuted.setBlockable(false);
  lockedMuted.setGroup(AlphaNotificationChannels.ASSISTANT);

  NotificationChannel unlockedMuted = AlphaNotificationChannels.normalizedChannel(context, agentRow, lockedMuted);
  assertNotNull(unlockedMuted);
  assertEquals(NotificationManager.IMPORTANCE_NONE, unlockedMuted.getImportance());
  assertTrue(unlockedMuted.isBlockable());
  assertFalse(unlockedMuted.canShowBadge());
 }

 @Test public void describeDowngradesExistingAgentStatusChannelWithoutTouchingAlerts() {
  Context context = RuntimeEnvironment.getApplication();
  NotificationManager manager = context.getSystemService(NotificationManager.class);
  assertNotNull(manager);

  manager.createNotificationChannelGroup(new NotificationChannelGroup(AlphaNotificationChannels.ASSISTANT, "Assistant"));
  NotificationChannel existingAgent = new NotificationChannel(
   AlphaNotificationChannels.AGENT_STATUS_CHANNEL,
   "Alpha assistant",
   NotificationManager.IMPORTANCE_LOW
  );
  existingAgent.setBlockable(false);
  existingAgent.setGroup(AlphaNotificationChannels.ASSISTANT);
  manager.createNotificationChannel(existingAgent);

  NotificationChannel alerts = new NotificationChannel(
   "eliza-agent-alerts",
   "Alpha alerts",
   NotificationManager.IMPORTANCE_LOW
  );
  alerts.setShowBadge(true);
  alerts.setBlockable(false);
  manager.createNotificationChannel(alerts);

  AlphaNotificationChannels.describe(context);

  NotificationChannel updatedAgent = manager.getNotificationChannel(AlphaNotificationChannels.AGENT_STATUS_CHANNEL);
  assertNotNull(updatedAgent);
  assertEquals("Alpha assistant", updatedAgent.getName().toString());
  assertEquals(AlphaNotificationChannels.ASSISTANT, updatedAgent.getGroup());
  assertEquals(NotificationManager.IMPORTANCE_MIN, updatedAgent.getImportance());

  NotificationChannel untouchedAlerts = manager.getNotificationChannel("eliza-agent-alerts");
  assertNotNull(untouchedAlerts);
  assertEquals(NotificationManager.IMPORTANCE_LOW, untouchedAlerts.getImportance());
  assertTrue(untouchedAlerts.canShowBadge());
  assertFalse(untouchedAlerts.isBlockable());
  assertNull(untouchedAlerts.getGroup());
 }

 @Test public void describeNeverRaisesOwnerMutedAgentStatusChannel() {
  Context context = RuntimeEnvironment.getApplication();
  NotificationManager manager = context.getSystemService(NotificationManager.class);
  assertNotNull(manager);

  manager.createNotificationChannelGroup(new NotificationChannelGroup(AlphaNotificationChannels.ASSISTANT, "Assistant"));
  NotificationChannel muted = new NotificationChannel(
   AlphaNotificationChannels.AGENT_STATUS_CHANNEL,
   "Alpha assistant",
   NotificationManager.IMPORTANCE_NONE
  );
  muted.setBlockable(false);
  muted.setGroup(AlphaNotificationChannels.ASSISTANT);
  manager.createNotificationChannel(muted);

  AlphaNotificationChannels.describe(context);

  NotificationChannel updated = manager.getNotificationChannel(AlphaNotificationChannels.AGENT_STATUS_CHANNEL);
  assertNotNull(updated);
  assertEquals(NotificationManager.IMPORTANCE_NONE, updated.getImportance());
 }

 @After public void forgetHostGroups() {
  NativeNotificationChannels.setHostAssignedGroups(Set.of());
 }

 @Test public void startupGroupsOnlyExistingEligibleChannelsAndNeverMovesAnOwnersChannel() {
  Context context = RuntimeEnvironment.getApplication();
  NotificationManager manager = context.getSystemService(NotificationManager.class);
  manager.createNotificationChannelGroup(new NotificationChannelGroup("custom", "Custom"));
  NotificationChannel custom = new NotificationChannel("eliza_alerts", "My alerts", NotificationManager.IMPORTANCE_NONE);
  custom.setGroup("custom");
  custom.setShowBadge(false);
  manager.createNotificationChannel(custom);
  for (String id : Set.of("alpha_workflow_steps", "alpha_workflow_approvals", "alpha-hosted-results",
                          "alpha.notes.recording", "alpha.maps.navigation", "eliza_quiet",
                          "alpha_reminders", "alpha_reminders-due", "alpha-phone-calls", "alpha-messages")) {
   NotificationChannel channel = new NotificationChannel(id, id, NotificationManager.IMPORTANCE_LOW);
   channel.setShowBadge(false);
   channel.setLockscreenVisibility(Notification.VISIBILITY_SECRET);
   manager.createNotificationChannel(channel);
  }
  AlphaNotificationChannels.describe(context);
  AlphaNotificationChannels.describe(context);
  for (String id : Set.of("alpha_workflow_steps", "alpha_workflow_approvals")) {
   assertEquals(AlphaNotificationChannels.WORKFLOWS, manager.getNotificationChannel(id).getGroup());
  }
  for (String id : Set.of("alpha.notes.recording", "alpha.maps.navigation")) {
   assertEquals(AlphaNotificationChannels.ONGOING, manager.getNotificationChannel(id).getGroup());
  }
  for (String id : Set.of("alpha_reminders", "alpha_reminders-due", "alpha-phone-calls", "alpha-messages")) {
   assertNull(manager.getNotificationChannel(id).getGroup());
  }
  assertEquals(AlphaNotificationChannels.MAIL_AND_BRIEFS, manager.getNotificationChannel("alpha-hosted-results").getGroup());
  NotificationChannel quiet = manager.getNotificationChannel("eliza_quiet");
  assertEquals(AlphaNotificationChannels.ASSISTANT, quiet.getGroup());
  assertEquals(NotificationManager.IMPORTANCE_LOW, quiet.getImportance());
  assertEquals(Notification.VISIBILITY_SECRET, quiet.getLockscreenVisibility());
  assertFalse(quiet.canShowBadge());
  NotificationChannel retained = manager.getNotificationChannel("eliza_alerts");
  assertEquals("custom", retained.getGroup());
  assertEquals(NotificationManager.IMPORTANCE_NONE, retained.getImportance());
  assertFalse(retained.canShowBadge());
  assertNull(manager.getNotificationChannel("eliza_updates"));
 }

 @Test public void firstMailWorkflowAndOngoingChannelsGetTheirGroupsBeforePosting() {
  Context context = RuntimeEnvironment.getApplication();
  NotificationManager manager = context.getSystemService(NotificationManager.class);
  manager.createNotificationChannel(new NotificationChannel(InboxNoticeDelivery.CHANNEL, "Mail", NotificationManager.IMPORTANCE_NONE));
  manager.createNotificationChannel(new NotificationChannel(AlphaNotificationChannels.STEPS, "Steps", NotificationManager.IMPORTANCE_DEFAULT));
  AlphaNotificationChannels.groupExisting(context, InboxNoticeDelivery.CHANNEL, AlphaNotificationChannels.STEPS);
  assertEquals(AlphaNotificationChannels.MAIL_AND_BRIEFS, manager.getNotificationChannel(InboxNoticeDelivery.CHANNEL).getGroup());
  assertEquals(NotificationManager.IMPORTANCE_NONE, manager.getNotificationChannel(InboxNoticeDelivery.CHANNEL).getImportance());
  assertEquals(AlphaNotificationChannels.WORKFLOWS, manager.getNotificationChannel(AlphaNotificationChannels.STEPS).getGroup());
  NotificationChannel note = new NotificationChannel(AlphaNoteRecordingService.CHANNEL, "Notes", NotificationManager.IMPORTANCE_LOW);
  note.setShowBadge(false);
  AlphaNotificationChannels.create(context, manager, note);
  assertEquals(AlphaNotificationChannels.ONGOING, manager.getNotificationChannel(note.getId()).getGroup());
  assertFalse(manager.getNotificationChannel(note.getId()).canShowBadge());
  NotificationChannel agent = AlphaNotificationChannels.agentStatus(context,
   new NotificationChannel(AlphaNotificationChannels.AGENT_STATUS_CHANNEL, "Agent", NotificationManager.IMPORTANCE_LOW));
  assertEquals(AlphaNotificationChannels.ASSISTANT, agent.getGroup());
  assertEquals(Notification.VISIBILITY_SECRET, agent.getLockscreenVisibility());
 }

 private static boolean postOccurrence(Context context, String priority) throws Exception {
  if (!AlphaNotificationChannels.prepareProjection(context, priority)) return false;
  JSONObject notice = new JSONObject().put("id", UUID.randomUUID().toString()).put("nativeEpoch", UUID.randomUUID().toString())
   .put("nativeSequence", 1).put("category", "reminder").put("priority", priority).put("createdAt", 1_800_000_000_000L)
   .put("title", "Test").put("body", "Today").put("data", new JSONObject().put("ownerType", "occurrence"));
  return NativeNotificationProjector.post(context, Activity.class, "a".repeat(64), notice);
 }

 @Test public void shadeHidesBothPartsOfSensitiveUpdatesWithoutChangingTheirTapOrSource() throws Exception {
  Context context = RuntimeEnvironment.getApplication();
  Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
  NotificationManager manager = context.getSystemService(NotificationManager.class);
  AlphaNotificationChannels.describe(context);
  assertTrue(AlphaNotificationChannels.prepareProjection(context, "normal"));
  for (String[] pair : new String[][] {{"Verification code", "A1B2C3"}, {"Login code", "123 456"},
                                     {"Account", "sgnl://linkdevice?uuid=test"}, {"Low balance", "Balance is $14.20"},
                                     {"Project", "Meeting moved to Friday"}}) {
   JSONObject notice = new JSONObject().put("id", UUID.randomUUID().toString()).put("nativeEpoch", UUID.randomUUID().toString())
    .put("nativeSequence", 1).put("category", "reminder").put("priority", "normal").put("createdAt", 1_800_000_000_000L)
    .put("title", pair[0]).put("body", pair[1]).put("data", new JSONObject().put("ownerType", "occurrence")).put("deepLink", "/chat");
   String original = notice.toString();
   JSONObject shown = AlphaAgentNoticesPlugin.shadeContent(notice);
   assertEquals(original, notice.toString());
   assertEquals(notice.getString("id"), shown.getString("id"));
   assertEquals("/chat", shown.getString("deepLink"));
   assertTrue(NativeNotificationProjector.post(context, Activity.class, "a".repeat(64), shown));
   assertEquals(1, manager.getActiveNotifications().length);
   Notification row = manager.getActiveNotifications()[0].getNotification();
   boolean ordinary = "Project".equals(pair[0]);
   assertEquals(ordinary ? pair[0] : "Alpha", row.extras.getCharSequence(Notification.EXTRA_TITLE));
   String body = ordinary ? pair[1] : "Open Alpha to view this update.";
   assertEquals(body, row.extras.getCharSequence(Notification.EXTRA_TEXT));
   assertEquals(body, row.extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
   assertNotNull(row.contentIntent);
   manager.cancelAll();
  }
 }

 @Test public void projectorUsesGroupedChannelsWithoutCreatingUpdatesForOtherPriorities() throws Exception {
  Context context = RuntimeEnvironment.getApplication();
  Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
  NotificationManager manager = context.getSystemService(NotificationManager.class);
  AlphaNotificationChannels.describe(context);
  for (String[] pair : new String[][] {{"high", "eliza_notifications"}, {"urgent", "eliza_alerts"},
                                      {"low", "eliza_quiet"}, {"normal", "eliza_updates"}}) {
   assertNull(manager.getNotificationChannel("eliza_updates"));
   assertTrue(postOccurrence(context, pair[0]));
   assertEquals(1, manager.getActiveNotifications().length);
   assertEquals(pair[1], manager.getActiveNotifications()[0].getNotification().getChannelId());
   assertEquals(AlphaNotificationChannels.ASSISTANT, manager.getNotificationChannel(pair[1]).getGroup());
   manager.cancelAll();
  }
 }

 @Test public void projectorRespectsBlockedAssistantAndOwnerChosenUpdatesGroups() throws Exception {
  Context context = RuntimeEnvironment.getApplication();
  Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
  NotificationManager manager = context.getSystemService(NotificationManager.class);
  AlphaNotificationChannels.describe(context);
  NotificationChannelGroup blocked = new NotificationChannelGroup(AlphaNotificationChannels.ASSISTANT, "Assistant");
  ReflectionHelpers.setField(blocked, "mBlocked", true);
  manager.createNotificationChannelGroup(blocked);
  assertFalse(postOccurrence(context, "normal"));
  assertFalse(postOccurrence(context, "high"));
  assertNull(manager.getNotificationChannel("eliza_updates"));
  assertNull(manager.getNotificationChannel("eliza_notifications"));
  assertEquals(0, manager.getActiveNotifications().length);
  manager.createNotificationChannelGroup(new NotificationChannelGroup("custom", "My updates"));
  NotificationChannel updates = new NotificationChannel("eliza_updates", "Updates", NotificationManager.IMPORTANCE_DEFAULT);
  updates.setGroup("custom");
  manager.createNotificationChannel(updates);
  assertTrue(postOccurrence(context, "high"));
  assertEquals("custom", manager.getNotificationChannel("eliza_updates").getGroup());
  assertEquals(1, manager.getActiveNotifications().length);
  assertEquals("eliza_updates", manager.getActiveNotifications()[0].getNotification().getChannelId());
 }

 @Test public void statusNotificationIsQuietLocalServiceCategoryWithoutDroppingContent() {
  Context context = RuntimeEnvironment.getApplication();
  Notification base = new Notification.Builder(context, AlphaNotificationChannels.AGENT_STATUS_CHANNEL)
   .setSmallIcon(android.R.drawable.ic_dialog_info)
   .setContentTitle("Alpha")
   .setContentText("Running on this phone")
   .setOngoing(true)
   .build();

  Notification quiet = AlphaNotificationChannels.configureAgentStatusNotification(context, base);
  assertEquals(AlphaNotificationChannels.AGENT_STATUS_CHANNEL, quiet.getChannelId());
  assertEquals(Notification.CATEGORY_SERVICE, quiet.category);
  assertEquals(Notification.VISIBILITY_SECRET, quiet.visibility);
  assertTrue((quiet.flags & Notification.FLAG_LOCAL_ONLY) != 0);
  assertTrue((quiet.flags & Notification.FLAG_ONGOING_EVENT) != 0);
  assertEquals("Alpha", quiet.extras.getString(Notification.EXTRA_TITLE));
  assertEquals("Running on this phone", quiet.extras.getString(Notification.EXTRA_TEXT));
 }

 @Test public void statusNotificationStripsDuplicatedTitlePrefixFromContentText() {
  Context context = RuntimeEnvironment.getApplication();
  Notification base = new Notification.Builder(context, AlphaNotificationChannels.AGENT_STATUS_CHANNEL)
   .setSmallIcon(android.R.drawable.ic_dialog_info)
   .setContentTitle("Alpha")
   .setContentText("Alpha is running on this phone.")
   .setOngoing(true)
   .build();

  Notification quiet = AlphaNotificationChannels.configureAgentStatusNotification(context, base);
  assertEquals("Alpha", quiet.extras.getString(Notification.EXTRA_TITLE));
  assertEquals("Running on this phone", quiet.extras.getString(Notification.EXTRA_TEXT));
  assertEquals("Ready on screen", AlphaNotificationChannels.deduplicateTitlePrefix("Ask Alpha", "Ready on screen"));
  assertEquals("Running locally", AlphaNotificationChannels.deduplicateTitlePrefix("Alpha", "Alpha running locally."));
 }
}
