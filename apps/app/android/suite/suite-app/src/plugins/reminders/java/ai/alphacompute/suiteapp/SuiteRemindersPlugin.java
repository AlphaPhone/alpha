package ai.alphacompute.suiteapp;

import ai.eliza.plugins.reminders.ReminderConfiguration;
import ai.eliza.plugins.reminders.ReminderPlugin;
import android.Manifest;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;

/** Standalone {@code ElizaReminders} plugin scheduling and tracking durable reminder alarms. */
@CapacitorPlugin(name = "ElizaReminders", permissions = {
    @Permission(alias = "notifications", strings = { Manifest.permission.POST_NOTIFICATIONS })
})
public final class SuiteRemindersPlugin extends ReminderPlugin {
    static final ReminderConfiguration CONFIGURATION = new ReminderConfiguration(
        "alpha-reminders-envelope",
        "alpha-reminders-fallback",
        "alpha-reminder-taps:v1",
        "alpha_reminders",
        "Reminders",
        "Scheduled Alpha reminders",
        "Reminder",
        "ai.alphacompute.reminders.REMIND",
        "ai.alphacompute.reminders.DECISION",
        "ai.alphacompute.reminders.OPEN",
        "alpha-reminder-alarm:",
        "alpha-reminder-decision:",
        "alpha-reminder-tap:",
        "reminderId",
        "occurrenceId",
        "decision",
        "alpha-reminder:",
        SuiteReminderReceiver.class,
        SuiteAppActivity.class,
        "Ask Alpha"
    );

    public SuiteRemindersPlugin() {
        super(CONFIGURATION, KeystoreReminderStore.FACTORY);
    }
}
