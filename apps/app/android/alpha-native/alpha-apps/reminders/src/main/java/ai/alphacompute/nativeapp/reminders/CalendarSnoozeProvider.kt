// spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
package ai.alphacompute.nativeapp.reminders

import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.CalendarSnoozeRequest
import ai.alphacompute.nativeapp.common.ipc.forSession
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

class CalendarSnoozeProvider : ContentProvider() {
    private val busy = AtomicBoolean()

    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val app = context?.applicationContext ?: return null
        if (method != CalendarSnoozeRequest.METHOD || extras != null || !allowed(app)) return null
        val request = CalendarSnoozeRequest.read(arg, System.currentTimeMillis()) ?: return null
        if (!busy.compareAndSet(false, true)) return null
        return try {
            val saved = runBlocking(Dispatchers.IO) {
                withTimeoutOrNull(9_500L) { save(app, request) }
            }
            if (saved != true) null else Bundle().apply { putString(CalendarSnoozeRequest.SAVED, request.receipt) }
        } catch (_: Exception) {
            null
        } finally {
            busy.set(false)
        }
    }

    private fun allowed(app: Context): Boolean {
        val uid = Binder.getCallingUid()
        val pm = app.packageManager
        return UserHandle.getUserHandleForUid(uid) == Process.myUserHandle() &&
            app.checkCallingPermission(CalendarSnoozeRequest.PERMISSION) == PackageManager.PERMISSION_GRANTED &&
            pm.getPackagesForUid(uid)?.singleOrNull() == CalendarSnoozeRequest.CALENDAR &&
            pm.checkSignatures(Process.myUid(), uid) == PackageManager.SIGNATURE_MATCH &&
            AlphaCrossAppIntents.isUnlocked(app)
    }

    private suspend fun save(app: Context, request: CalendarSnoozeRequest): Boolean {
        val probe = AndroidBinderBrokerProbe(app)
        try {
            if (!probe.tryBind({}, {})) return false
            val active = withTimeoutOrNull(3_000L) { probe.alertSession.first { it?.resident != null } } ?: return false
            val session = active.resident ?: return false
            if (!request.matches(session)) return false
            fun current() = probe.isConnected && probe.alertSession.value === active &&
                probe.ownerSession.value === session && AlphaCrossAppIntents.isUnlocked(app)
            if (!current()) return false
            return AlphaRemindersDatabase(app, session.ownerScope).use { database ->
                val persistence = SqliteRemindersPersistence(database)
                snoozeFromCalendar(
                    request.id, request.revision, request.untilMs,
                    persistence,
                    RemindersAgentClient(probe.forSession(session)),
                    AndroidReminderAlarmScheduler(app, session.ownerScope, persistence::loadItem),
                    System::currentTimeMillis, ::current,
                )
            }
        } finally {
            probe.unbind()
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
}
