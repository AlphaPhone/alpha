// spec/app/photos/viewer.md, "Story: Share what I am looking at"
package ai.alphacompute.nativeapp.photos

import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.AlphaIntentUriGrants
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import java.io.FileNotFoundException
import java.util.UUID

internal class PhotoDraft {
    private class Offer(val uri: Uri, val target: String, val jpeg: ByteArray, val expires: Long)
    private var pending: Offer? = null

    @Synchronized fun offer(authority: String, target: String, jpeg: ByteArray, now: Long): Intent {
        val uri = Uri.Builder().scheme("content").authority(authority).appendPath("${UUID.randomUUID()}.jpg").build()
        pending = Offer(uri, target, jpeg, now + TIMEOUT)
        return AlphaIntentUriGrants.buildShareSingleIntent(uri, "image/jpeg", "Photo.jpg")
            .setPackage(target)
            .putExtra(Intent.EXTRA_SUBJECT, "Photo.jpg")
    }

    @Synchronized fun discard(uri: Uri) {
        if (pending?.uri == uri) pending = null
    }

    @Synchronized fun take(uri: Uri, target: String, now: Long): ByteArray? {
        val offer = pending?.takeIf { it.uri == uri && it.target == target } ?: return null
        pending = null
        return offer.jpeg.takeIf { now < offer.expires }
    }

    companion object {
        const val TIMEOUT = 30_000L
    }
}

class PhotoDraftProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "image/jpeg"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val app = context ?: throw FileNotFoundException()
        val target = callingPackage ?: throw FileNotFoundException()
        if (mode != "r" || !allowed(app, target)) throw FileNotFoundException()
        val image = draft.take(uri, target, SystemClock.elapsedRealtime()) ?: throw FileNotFoundException()
        return openPipeHelper(uri, "image/jpeg", null, image) { pipe, _, _, _, bytes ->
            runCatching { ParcelFileDescriptor.AutoCloseOutputStream(pipe).use { it.write(bytes) } }
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        private val draft = PhotoDraft()
        private val recipients = listOf("ai.alphacompute.os.overlay", "ai.alphacompute.native.assistant")

        private fun allowed(context: Context, target: String): Boolean =
            target in recipients && AlphaCrossAppIntents.isUnlocked(context) && runCatching {
                context.packageManager.checkSignatures(context.packageName, target) == PackageManager.SIGNATURE_MATCH
            }.getOrDefault(false)

        internal fun launch(context: Context, jpeg: ByteArray): Boolean {
            for (target in recipients) {
                if (!allowed(context, target)) continue
                val intent = draft.offer("${context.packageName}.photo-draft", target, jpeg, SystemClock.elapsedRealtime())
                val uri = requireNotNull(intent.clipData?.getItemAt(0)?.uri)
                if (runCatching { context.startActivity(intent) }.isSuccess) {
                    Handler(Looper.getMainLooper()).postDelayed({ draft.discard(uri) }, PhotoDraft.TIMEOUT)
                    return true
                }
                draft.discard(uri)
            }
            return false
        }
    }
}
