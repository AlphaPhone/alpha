// spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.CalendarSnoozeRequest
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal suspend fun requestCalendarSnooze(
    context: Context,
    item: CalendarReminder,
    untilMs: Long,
    session: ResidentSession,
    current: () -> Boolean,
): Boolean {
    val request = CalendarSnoozeRequest.create(session, item.id, item.revision, untilMs) ?: return false
    if (item.completedAtMs != null || item.alertMinutes == null) return false
    return calendarReminderCall(context, CalendarSnoozeRequest.METHOD, request.argument, current) == request.receipt
}

internal suspend fun calendarReminderCall(
    context: Context, method: String, argument: String, current: () -> Boolean,
): String? = withContext(Dispatchers.IO) {
    fun ready() = current() && AlphaCrossAppIntents.isUnlocked(context)
    if (!ready()) return@withContext null
    try {
        val pm = context.packageManager
        val authority = CalendarSnoozeRequest.AUTHORITY
        val provider = pm.resolveContentProvider(authority, 0) ?: return@withContext null
        if (provider.packageName != CalendarSnoozeRequest.REMINDERS ||
            provider.readPermission != CalendarSnoozeRequest.PERMISSION ||
            provider.writePermission != CalendarSnoozeRequest.PERMISSION ||
            pm.checkSignatures(context.packageName, provider.packageName) != PackageManager.SIGNATURE_MATCH
        ) return@withContext null
        val uri = Uri.Builder().scheme("content").authority(authority).build()
        context.contentResolver.acquireUnstableContentProviderClient(uri)?.use { client ->
            ensureActive()
            if (!ready()) return@use null
            val reply = client.call(method, argument, null) ?: return@use null
            if (reply.size() == 1 && ready()) reply.getString(CalendarSnoozeRequest.SAVED) else null
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
