// spec/app/account/google.md, "A readback replaces the accounts, says when one allows less than before, and forgets the mail of every account no longer listed or no longer readable"
package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.nativeapp.common.ipc.MailRevocation
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

class InboxGrantProvider : ContentProvider() {
    companion object {
        private val live = mutableMapOf<InboxStore, String>()

        internal fun watch(store: InboxStore, owner: String): () -> Unit {
            live[store] = owner
            return { live.remove(store) }
        }

        private suspend fun forgetActive(request: MailRevocation) = withContext(Dispatchers.Main.immediate) {
            live.filterValues { it == request.owner }.keys.forEach { it.forget(request) }
        }
    }

    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val app = context?.applicationContext ?: return null
        val uid = Binder.getCallingUid()
        val pm = app.packageManager
        if (method != MailRevocation.METHOD || extras != null || UserHandle.getUserHandleForUid(uid) != Process.myUserHandle() ||
            app.checkCallingPermission(AlphaIpcContract.PERMISSION_AGENT_IPC) != PackageManager.PERMISSION_GRANTED ||
            pm.getPackagesForUid(uid)?.singleOrNull() != MailRevocation.SETTINGS ||
            pm.checkSignatures(Process.myUid(), uid) != PackageManager.SIGNATURE_MATCH
        ) return null
        val request = MailRevocation.read(arg) ?: return null
        return runCatching {
            runBlocking(Dispatchers.IO) {
                forgetActive(request)
                AlphaInboxCacheDatabase.forget(app, request)
                forgetActive(request)
            }
            Bundle().apply { putBoolean(MailRevocation.RECEIPT, true) }
        }.getOrNull()
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
}
