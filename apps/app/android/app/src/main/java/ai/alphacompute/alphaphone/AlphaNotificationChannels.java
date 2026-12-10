// spec/app/notices/index.md
package ai.alphacompute.alphaphone;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationChannelGroup;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;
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
 static final Row[] ROWS = {
  new Row(AGENT_STATUS_CHANNEL, 0, 0, ASSISTANT),
  new Row(InboxNoticeDelivery.CHANNEL, R.string.alpha_gmail_channel_name, R.string.alpha_gmail_channel_description, MAIL_AND_BRIEFS),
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
  NotificationChannel next = new NotificationChannel(row.id(), name, existing.getImportance());
  next.setDescription(description);
  next.setGroup(group);
  if (agentStatus) configureAgentStatusChannel(next, existing.hasUserSetImportance());
  return next;
 }

 static void describe(Context context) {
  try {
   NotificationManager manager = context.getSystemService(NotificationManager.class);
   if (manager == null) return;
   for (Row row : ROWS) {
    NotificationChannel existing = manager.getNotificationChannel(row.id());
    if (existing == null) continue;
    NotificationChannel next = normalizedChannel(context, row, existing);
    if (next == null) continue;
    String group = next.getGroup();
    if (group != null && group.equals(row.group()) && !hasGroup(manager, group)) {
     manager.createNotificationChannelGroup(new NotificationChannelGroup(group, context.getString(groupName(group))));
    }
    manager.createNotificationChannel(next);
   }
  } catch (RuntimeException unavailable) {
   android.util.Log.w("AlphaNotificationChannels", "Channel groups unchanged");
  }
 }

 private static boolean hasGroup(NotificationManager manager, String id) {
  for (NotificationChannelGroup group : manager.getNotificationChannelGroups()) {
   if (id.equals(group.getId())) return true;
  }
  return false;
 }

 private static int groupName(String id) {
  for (Group group : GROUPS) if (group.id().equals(id)) return group.name();
  throw new IllegalArgumentException("Unknown channel group");
 }
}
