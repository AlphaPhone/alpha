// spec/app/assistant/context.md, "Story: Keep reviewed email and voice-note context out of my request words"
package ai.alphacompute.nativeapp.common.ipc

import ai.alphacompute.ipc.AlphaAppAsk
import ai.alphacompute.ipc.AlphaIpcContract
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

class ReviewedEmail private constructor(
    val from: String,
    val to: List<String>,
    val subject: String,
    val bodyText: String,
    val json: String,
) {
    companion object {
        private fun valid(value: String, max: Int, multiline: Boolean = false): Boolean =
            value.length <= max && value.none {
                it == '\u2028' || it == '\u2029' || (it.isISOControl() && !(multiline && it in "\r\n\t"))
            } && value.toByteArray().toString(Charsets.UTF_8) == value

        private fun quote(value: String) = "\"" + BinderJsonCodec.escape(value) + "\""

        fun create(from: String, to: List<String>, subject: String, bodyText: String): ReviewedEmail? {
            if (!valid(from, 512) || to.size > 50 || to.any { !valid(it, 512) } ||
                !valid(subject, 1000) || !valid(bodyText, 48_000, multiline = true) || bodyText.isBlank()
            ) return null
            val receivers = to.joinToString(",", "[", "]", transform = ::quote)
            val canonical = """{"from":${quote(from)},"to":$receivers,"subject":${quote(subject)},"bodyText":${quote(bodyText)}}"""
            if (canonical.toByteArray().size > 48_000) return null
            return ReviewedEmail(from, to.toList(), subject, bodyText, canonical)
        }

        internal fun parse(json: String): ReviewedEmail? = runCatching {
            val obj = JSONObject(json)
            val to = obj.getJSONArray("to")
            if (to.length() > 50) return null
            create(obj.getString("from"), List(to.length()) { to.getString(it) }, obj.getString("subject"), obj.getString("bodyText"))
                ?.takeIf { it.json == json }
        }.getOrNull()
    }
}

// spec/app/inbox/message.md, "Story: Ask Alpha about a message"
class ReviewedEmailTurn private constructor(val question: String, val email: ReviewedEmail) {
    fun launch(context: Context, session: ResidentSession): Boolean = runCatching {
        val pm = context.packageManager
        if (pm.checkSignatures(context.packageName, OVERLAY) != PackageManager.SIGNATURE_MATCH) return false
        context.startActivity(request(context.packageName, pm.getApplicationInfo(OVERLAY, 0).uid, session))
        true
    }.getOrDefault(false)

    internal fun request(packageName: String, overlayUid: Int, session: ResidentSession): Intent {
        val opened = SystemClock.elapsedRealtime()
        val source = Source(overlayUid, opened, this, session)
        return Intent(ACTION)
            .setComponent(AlphaCrossAppIntents.trustedAskTarget(OVERLAY))
            .putExtra(AlphaBinderContract.EXTRA_ASSIST_PACKAGE, packageName)
            .putExtra(AlphaIpcContract.EXTRA_OWNER_SCOPE, session.ownerScope)
            .putExtra(AlphaIpcContract.EXTRA_OWNER_EPOCH, session.epoch)
            .putExtra(AlphaAppAsk.REQUESTED_AT, opened)
            .putExtras(Bundle().apply { putBinder(ACTION, source) })
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private class Source(
        private val uid: Int,
        private val opened: Long,
        turn: ReviewedEmailTurn,
        private val session: ResidentSession,
    ) : Binder() {
        private val value = AtomicReference<ReviewedEmailTurn?>(turn)

        init {
            Handler(Looper.getMainLooper()).postDelayed({ value.set(null) }, AlphaAppAsk.MAX_AGE_MS)
        }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != IBinder.FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
            if (reply == null || Binder.getCallingUid() != uid ||
                SystemClock.elapsedRealtime() - opened !in 0L..AlphaAppAsk.MAX_AGE_MS ||
                data.readString() != session.ownerScope || data.readLong() != session.epoch
            ) return false
            val turn = value.getAndSet(null) ?: return false
            reply.writeString(turn.question)
            reply.writeString(turn.email.json)
            return true
        }
    }

    companion object {
        const val ACTION = "ai.alphacompute.os.overlay.REVIEWED_EMAIL"
        private const val OVERLAY = "ai.alphacompute.os.overlay"

        fun create(question: String, email: ReviewedEmail): ReviewedEmailTurn? =
            if (question.isBlank() || question.length > 4_096) null else ReviewedEmailTurn(question.trim(), email)

        suspend fun consume(intent: Intent, session: ResidentSession): ReviewedEmailTurn? = withContext(Dispatchers.IO) {
            if (intent.action != ACTION || !AlphaAppAsk.matchesOwner(
                    intent, session.ownerScope, session.epoch, SystemClock.elapsedRealtime(),
                )
            ) return@withContext null
            val source = intent.extras?.getBinder(ACTION) ?: return@withContext null
            val request = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                request.writeString(session.ownerScope)
                request.writeLong(session.epoch)
                if (!source.transact(IBinder.FIRST_CALL_TRANSACTION, request, reply, 0)) return@withContext null
                val question = reply.readString() ?: return@withContext null
                val email = ReviewedEmail.parse(reply.readString() ?: return@withContext null) ?: return@withContext null
                create(question, email)
            } catch (_: android.os.RemoteException) {
                null
            } catch (_: RuntimeException) {
                null
            } finally {
                reply.recycle()
                request.recycle()
            }
        }
    }
}
