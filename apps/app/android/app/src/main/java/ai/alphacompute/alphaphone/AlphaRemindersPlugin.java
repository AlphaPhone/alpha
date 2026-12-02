// spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"; spec/app/platform/index.md, "Story: Reach the phone's native capabilities"
package ai.alphacompute.alphaphone;

import ai.eliza.plugins.reminders.ReminderConfiguration;
import ai.eliza.plugins.reminders.ReminderPlugin;
import ai.eliza.plugins.reminders.SecureStringStore;
import android.Manifest;
import android.content.Context;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;

/** Monolith {@code ElizaReminders} plugin scheduling and tracking durable reminder alarms. */
@CapacitorPlugin(name = "ElizaReminders", permissions = {
 @Permission(alias = "notifications", strings = { Manifest.permission.POST_NOTIFICATIONS })
})
public final class AlphaRemindersPlugin extends ReminderPlugin {
 static final ReminderConfiguration CONFIGURATION = new ReminderConfiguration(
  "alpha-reminders-envelope",
  "alpha-reminders-legacy",
  "alpha-reminder-taps:v1",
  "alpha_reminders",
  "Reminders",
  "Scheduled Alpha reminders",
  "Reminder",
  "ai.alphacompute.alphaphone.reminders.REMIND",
  "ai.alphacompute.alphaphone.reminders.DECISION",
  "ai.alphacompute.alphaphone.reminders.OPEN",
  "alpha-reminder-alarm:",
  "alpha-reminder-decision:",
  "alpha-reminder-tap:",
  "reminderId",
  "occurrenceId",
  "decision",
  "alpha-reminder:",
  AlphaReminderReceiver.class,
  MainActivity.class,
  "Ask Alpha",
  R.drawable.notification_icon
 );

 static final SecureStringStore.Factory STORAGE = AlphaRemindersPlugin::secureStore;

 private static SecureStringStore secureStore(Context context) {
  AlphaSecureSlots slots = AlphaSecureSlots.of(context);
  return new SecureStringStore() {
   @Override public String identity() { return "alpha-secure-slots:reminders"; }
   @Override public String read(String key) throws Exception { return slots.read(key); }
   @Override public void write(String key, String value) throws Exception { slots.write(key, value); }
  };
 }

 public AlphaRemindersPlugin() {
  super(CONFIGURATION, STORAGE);
 }
}
