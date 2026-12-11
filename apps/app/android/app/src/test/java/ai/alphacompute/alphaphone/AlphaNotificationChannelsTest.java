// spec/app/notices/index.md
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationChannelGroup;
import android.app.NotificationManager;
import android.content.Context;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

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
