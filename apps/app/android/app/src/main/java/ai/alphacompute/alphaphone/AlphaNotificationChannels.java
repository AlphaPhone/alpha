// spec/app/notices/posting.md, "A channel in a group the owner blocked is off, and reminder, call and text channels are in no group"
package ai.alphacompute.alphaphone;

import ai.eliza.plugins.notifications.NativeNotificationChannels;
import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationChannelGroup;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import java.util.Map;
import java.util.Set;
import java.util.Objects;

final class AlphaNotificationChannels {
 private AlphaNotificationChannels() {}
 static final String ASSISTANT = "alpha.group.assistant", MAIL_AND_BRIEFS = "alpha.group.mail-briefs", WORKFLOWS = "alpha.group.workflows", ONGOING = "alpha.group.ongoing";
 static final String AGENT_STATUS_CHANNEL = "eliza-agent";

 record Group(String id, int name) {}
 record Row(String id, int name, int description, String group) {}

 static final Group[] GROUPS = {
  new Group(ASSISTANT, R.string.alpha_channel_group_assistant),
  new Group(MAIL_AND_BRIEFS, R.string.alpha_channel_group_mail_briefs),
  new Group(WORKFLOWS, R.string.alpha_channel_group_workflows),
  new Group(ONGOING, R.string.alpha_channel_group_ongoing),
 };
 static final String STEPS = "alpha_workflow_steps", APPROVALS = "alpha_workflow_approvals";
 private record Projection(String id, int name, int importance) {}
 private static final Map<String, Projection> PROJECTIONS = Map.of(
  "urgent", new Projection("eliza_alerts", R.string.alpha_channel_alerts, NotificationManager.IMPORTANCE_HIGH),
  "high", new Projection("eliza_notifications", R.string.alpha_channel_notifications, NotificationManager.IMPORTANCE_HIGH),
  "normal", new Projection("eliza_updates", R.string.alpha_channel_updates, NotificationManager.IMPORTANCE_DEFAULT),
  "low", new Projection("eliza_quiet", R.string.alpha_channel_quiet, NotificationManager.IMPORTANCE_LOW)
 );
 static final Row[] ROWS = {
  new Row(AGENT_STATUS_CHANNEL, 0, 0, ASSISTANT),
  new Row(InboxNoticeDelivery.CHANNEL, R.string.alpha_gmail_channel_name, R.string.alpha_gmail_channel_description, MAIL_AND_BRIEFS),
  new Row(HostedDigestNotices.CHANNEL, 0, 0, MAIL_AND_BRIEFS),
  new Row(STEPS, 0, 0, WORKFLOWS),
  new Row(APPROVALS, 0, 0, WORKFLOWS),
  new Row(AlphaNoteRecordingService.CHANNEL, 0, 0, ONGOING),
  new Row(AlphaNavigationService.CHANNEL, 0, 0, ONGOING),
 };

 static NotificationChannel configureAgentStatusChannel(NotificationChannel channel) {
  return configureAgentStatusChannel(channel, channel.hasUserSetImportance());
 }

 private static NotificationChannel configureAgentStatusChannel(NotificationChannel channel, boolean preserveImportance) {
  if (!preserveImportance && channel.getImportance() > NotificationManager.IMPORTANCE_MIN) {
   channel.setImportance(NotificationManager.IMPORTANCE_MIN);
  }
  channel.setShowBadge(false);
  channel.setLockscreenVisibility(Notification.VISIBILITY_SECRET);
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
   channel.setBlockable(true);
  }
  return channel;
 }

 static String deduplicateTitlePrefix(CharSequence title, CharSequence text) {
  if (text == null) return null;
  String rawText = text.toString().trim();
  if (title == null || rawText.isEmpty()) return rawText;
  String rawTitle = title.toString().trim();
  if (rawTitle.isEmpty()) return rawText;
  String lowerText = rawText.toLowerCase(java.util.Locale.US);
  String lowerTitle = rawTitle.toLowerCase(java.util.Locale.US);
  String stripped = null;
  if (lowerText.startsWith(lowerTitle + " is ") && rawText.length() > rawTitle.length() + 4) {
   stripped = rawText.substring(rawTitle.length() + 4).trim();
  } else if (lowerText.startsWith(lowerTitle + " ") && rawText.length() > rawTitle.length() + 1) {
   stripped = rawText.substring(rawTitle.length() + 1).trim();
  }
  if (stripped == null || stripped.isEmpty()) return rawText;
  if (stripped.endsWith(".") && stripped.indexOf('.') == stripped.length() - 1) {
   stripped = stripped.substring(0, stripped.length() - 1).trim();
  }
  if (stripped.isEmpty()) return rawText;
  return Character.toUpperCase(stripped.charAt(0)) + stripped.substring(1);
 }

 static Notification configureAgentStatusNotification(Context context, Notification base) {
  Notification.Builder builder = Notification.Builder.recoverBuilder(context, base)
   .setCategory(Notification.CATEGORY_SERVICE)
   .setVisibility(Notification.VISIBILITY_SECRET)
   .setLocalOnly(true);
  if (base.extras != null) {
   CharSequence title = base.extras.getCharSequence(Notification.EXTRA_TITLE);
   CharSequence text = base.extras.getCharSequence(Notification.EXTRA_TEXT);
   String normalized = deduplicateTitlePrefix(title, text);
   if (normalized != null && (text == null || !normalized.equals(text.toString()))) {
    builder.setContentText(normalized);
   }
  }
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
   builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_DEFERRED);
  }
  return builder.build();
 }

 private static boolean needsAgentStatusUpgrade(NotificationChannel existing) {
  boolean unlockNeeded = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !existing.isBlockable();
  boolean quietImportanceNeeded = !existing.hasUserSetImportance() && existing.getImportance() > NotificationManager.IMPORTANCE_MIN;
  return unlockNeeded || quietImportanceNeeded;
 }

 static NotificationChannel normalizedChannel(Context context, Row row, NotificationChannel existing) {
  CharSequence existingName = existing.getName();
  String currentName = existingName == null ? "" : existingName.toString();
  String name = row.name() == 0 ? currentName : context.getString(row.name());
  String description = row.description() == 0 ? existing.getDescription() : context.getString(row.description());
  String group = existing.getGroup() != null ? existing.getGroup() : row.group();
  boolean agentStatus = AGENT_STATUS_CHANNEL.equals(row.id());
  boolean needsQuietUpgrade = agentStatus && needsAgentStatusUpgrade(existing);
  if (!needsQuietUpgrade && Objects.equals(name, currentName) && Objects.equals(description, existing.getDescription()) && Objects.equals(group, existing.getGroup())) {
   return null;
  }
  existing.setName(name);
  existing.setDescription(description);
  existing.setGroup(group);
  if (agentStatus) configureAgentStatusChannel(existing, existing.hasUserSetImportance());
  return existing;
 }

 private static Row row(String id) {
  for (Row row : ROWS) if (row.id().equals(id)) return row;
  for (Projection projection : PROJECTIONS.values()) {
   if (projection.id().equals(id)) return new Row(id, 0, 0, ASSISTANT);
  }
  return null;
 }

 private static void ensureGroup(Context context, NotificationManager manager, String id) {
  if (manager.getNotificationChannelGroup(id) == null) {
   manager.createNotificationChannelGroup(new NotificationChannelGroup(id, context.getString(groupName(id))));
  }
 }

 static void describe(Context context) {
  NativeNotificationChannels.setHostAssignedGroups(Set.of(ASSISTANT));
  try {
   NotificationManager manager = context.getSystemService(NotificationManager.class);
   if (manager == null) return;
   for (NotificationChannel existing : manager.getNotificationChannels()) {
    Row row = row(existing.getId());
    if (row == null) continue;
    NotificationChannel next = normalizedChannel(context, row, existing);
    if (next == null) continue;
    if (row.group().equals(next.getGroup())) ensureGroup(context, manager, row.group());
    manager.createNotificationChannel(next);
   }
  } catch (RuntimeException unavailable) {
   android.util.Log.w("AlphaNotificationChannels", "Channel groups unchanged");
  }
 }

 static NotificationChannel agentStatus(Context context, NotificationChannel channel) {
  NotificationManager manager = context.getSystemService(NotificationManager.class);
  NotificationChannel previous = manager.getNotificationChannel(channel.getId());
  String group = previous == null ? null : previous.getGroup();
  if (group == null) {
   ensureGroup(context, manager, ASSISTANT);
   group = ASSISTANT;
  }
  channel.setGroup(group);
  return configureAgentStatusChannel(channel);
 }

 private static void group(Context context, NotificationManager manager, NotificationChannel channel) {
  if (channel.getGroup() != null) return;
  String id = Objects.requireNonNull(row(channel.getId())).group();
  ensureGroup(context, manager, id);
  channel.setGroup(id);
  manager.createNotificationChannel(channel);
 }

 static void groupExisting(Context context, String... ids) {
  NotificationManager manager = context.getSystemService(NotificationManager.class);
  for (String id : ids) {
   NotificationChannel channel = manager.getNotificationChannel(id);
   if (channel != null) group(context, manager, channel);
  }
 }

 static void create(Context context, NotificationManager manager, NotificationChannel channel) {
  NotificationChannel existing = manager.getNotificationChannel(channel.getId());
  group(context, manager, existing == null ? channel : existing);
 }

 static boolean prepareProjection(Context context, String priority) {
  Projection projection = PROJECTIONS.get(priority);
  NotificationManager manager = context.getSystemService(NotificationManager.class);
  if (projection == null || manager == null || !manager.areNotificationsEnabled()
      || (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)) return false;
  NotificationChannel prior = "high".equals(priority) ? manager.getNotificationChannel(PROJECTIONS.get("normal").id()) : null;
  if (prior != null) group(context, manager, prior);
  NotificationChannel channel = manager.getNotificationChannel(projection.id());
  if (channel == null) {
   NotificationChannelGroup group = manager.getNotificationChannelGroup(ASSISTANT);
   if (group != null && group.isBlocked() && (prior == null || ASSISTANT.equals(prior.getGroup()))) return false;
   channel = new NotificationChannel(projection.id(), context.getString(projection.name()), projection.importance());
   channel.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
  }
  group(context, manager, channel);
  return true;
 }

 private static int groupName(String id) {
  for (Group group : GROUPS) if (group.id().equals(id)) return group.name();
  throw new IllegalArgumentException("Unknown channel group");
 }
}
