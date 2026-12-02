// spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"
package ai.alphacompute.alphaphone;

import ai.eliza.plugins.reminders.ReminderEngine;
import ai.eliza.plugins.reminders.ReminderReceiver;
import android.content.Context;

/** Broadcast receiver restoring and dispatching scheduled monolith reminder alarms. */
public final class AlphaReminderReceiver extends ReminderReceiver {
 @Override protected ReminderEngine engine(Context context) {
  return ReminderEngine.get(context, AlphaRemindersPlugin.CONFIGURATION, AlphaRemindersPlugin.STORAGE);
 }
}
