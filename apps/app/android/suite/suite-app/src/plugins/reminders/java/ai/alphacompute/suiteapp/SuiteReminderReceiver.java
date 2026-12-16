package ai.alphacompute.suiteapp;

import ai.eliza.plugins.reminders.ReminderEngine;
import ai.eliza.plugins.reminders.ReminderReceiver;
import android.content.Context;

/** Broadcast receiver restoring and dispatching scheduled suite-app reminder alarms. */
public final class SuiteReminderReceiver extends ReminderReceiver {
    @Override protected ReminderEngine engine(Context context) {
        return ReminderEngine.get(context, SuiteRemindersPlugin.CONFIGURATION, KeystoreReminderStore.FACTORY);
    }
}
