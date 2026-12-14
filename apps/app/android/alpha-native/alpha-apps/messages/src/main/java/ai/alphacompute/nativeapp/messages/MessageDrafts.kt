package ai.alphacompute.nativeapp.messages

import ai.eliza.plugins.messages.SmsSendJournal
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

internal data class DraftIdentity(val owner: String, val address: String) {
    val scope = SmsSendJournal.sha256(owner)
    val target = SmsSendJournal.sha256(CarrierSend.recipients(address)?.sorted()?.joinToString(",") ?: address)
    val binding = "$scope/$target"
}

internal data class MessageDraft(
    val text: String = "",
    val pictures: List<MmsPicture> = emptyList(),
    val revision: String? = null,
    val pending: String? = null,
) {
    val empty get() = text.isEmpty() && pictures.isEmpty()

    fun replaceable(version: String?): Boolean = revision == version && pending == null

    fun reconciled(status: String?): MessageDraft? = when {
        pending == null -> this
        status == "sent" || status == "delivered" -> null
        status == "failed" || status == "denied" -> copy(pending = null)
        else -> this
    }

    fun encodePictures(): ByteArray {
        require(pictures.size <= SmsSendJournal.MAX_MMS_ATTACHMENTS)
        require(pictures.sumOf { it.bytes.size.toLong() } <= SmsSendJournal.MAX_MMS_BYTES)
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { stream ->
            stream.writeInt(pictures.size)
            for (picture in pictures) {
                stream.writeUTF(picture.mime)
                stream.writeInt(picture.bytes.size)
                stream.write(picture.bytes)
            }
        }
        return output.toByteArray()
    }

    companion object {
        fun decodePictures(bytes: ByteArray): List<MmsPicture> = DataInputStream(ByteArrayInputStream(bytes)).use { stream ->
            val count = stream.readInt()
            require(count in 0..SmsSendJournal.MAX_MMS_ATTACHMENTS)
            var remaining = SmsSendJournal.MAX_MMS_BYTES
            val pictures = List(count) {
                val mime = stream.readUTF()
                val size = stream.readInt()
                require(size in 1..remaining)
                remaining -= size
                MmsPicture(mime, ByteArray(size).also(stream::readFully))
            }
            require(stream.available() == 0)
            pictures
        }
    }
}

internal class DraftConflict : IllegalStateException()

internal class MessageDrafts private constructor(context: Context) : SQLiteOpenHelper(
    context, File(context.noBackupFilesDir, "message-drafts.db").absolutePath, null, 1,
) {
    val changes = MutableStateFlow(0L)
    private val cipher = DraftCipher("alpha.messages.drafts")
    private val selection = "owner=? AND target=?"

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE draft(owner TEXT NOT NULL,target TEXT NOT NULL,revision TEXT NOT NULL," +
                "pending TEXT UNIQUE,content BLOB NOT NULL,photos BLOB,PRIMARY KEY(owner,target))",
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unknown message draft version")

    private fun args(id: DraftIdentity) = arrayOf(id.scope, id.target)

    fun vacant(id: DraftIdentity): Boolean = readableDatabase.query(
        "draft", arrayOf("revision"), selection, args(id), null, null, null,
    ).use { !it.moveToFirst() }

    fun addresses(owner: String): List<String> {
        val scope = SmsSendJournal.sha256(owner)
        return readableDatabase.query(
            "draft", arrayOf("target", "content"), "owner=?", arrayOf(scope), null, null, "rowid DESC",
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val target = cursor.getString(0)
                    val bytes = cipher.decrypt(cursor.getBlob(1), "$scope/$target/content")
                    add(JSONObject(bytes.toString(Charsets.UTF_8)).getString("address"))
                }
            }
        }
    }

    fun read(id: DraftIdentity, status: (String) -> String?): MessageDraft? {
        val snapshot = readableDatabase.query(
            "draft", arrayOf("revision", "content", "photos", "pending"), selection, args(id), null, null, null,
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            val bytes = cipher.decrypt(cursor.getBlob(1), "${id.binding}/content")
            val payload = JSONObject(bytes.toString(Charsets.UTF_8))
            check(DraftIdentity(id.owner, payload.getString("address")).target == id.target)
            val pictures = if (cursor.isNull(2)) emptyList() else {
                MessageDraft.decodePictures(cipher.decrypt(cursor.getBlob(2), "${id.binding}/photos"))
            }
            MessageDraft(payload.getString("text"), pictures, cursor.getString(0), cursor.getString(3))
        }
        val operation = snapshot.pending ?: return snapshot
        val resolved = snapshot.reconciled(status(operation))
        if (resolved != snapshot) settle(operation, resolved == null)
        return resolved
    }

    fun save(id: DraftIdentity, draft: MessageDraft, writePictures: Boolean): String? {
        require(draft.text.length <= 32768 && id.address.length <= 512)
        val db = writableDatabase
        val revision = db.transaction {
            val existing = db.query(
                "draft", arrayOf("revision", "pending"), selection, args(id), null, null, null,
            ).use { c ->
                if (c.moveToFirst()) MessageDraft(revision = c.getString(0), pending = c.getString(1)) else MessageDraft()
            }
            if (!existing.replaceable(draft.revision)) throw DraftConflict()
            if (draft.empty) {
                if (existing.revision != null) check(db.delete("draft", selection, args(id)) == 1)
                null
            } else {
                val count = db.rawQuery("SELECT count(*) FROM draft", null).use { it.moveToFirst(); it.getInt(0) }
                require(existing.revision != null || count < 64)
                val next = UUID.randomUUID().toString()
                val content = JSONObject().put("address", id.address).put("text", draft.text).toString().toByteArray()
                val values = ContentValues().apply {
                    put("owner", id.scope)
                    put("target", id.target)
                    put("revision", next)
                    put("pending", draft.pending)
                    put("content", cipher.encrypt(content, "${id.binding}/content", canCreate = count == 0))
                    if (draft.pictures.isEmpty()) putNull("photos")
                    else if (writePictures || existing.revision == null) {
                        put("photos", cipher.encrypt(draft.encodePictures(), "${id.binding}/photos", canCreate = false))
                    }
                }
                if (existing.revision == null) db.insertOrThrow("draft", null, values)
                else check(db.update("draft", values, selection, args(id)) == 1)
                next
            }
        }
        if (draft.revision != null || revision != null) changes.update { it + 1 }
        return revision
    }

    fun settle(operation: String, sent: Boolean) {
        val db = writableDatabase
        val count = if (sent) db.delete("draft", "pending=?", arrayOf(operation))
        else db.update("draft", ContentValues().apply { putNull("pending") }, "pending=?", arrayOf(operation))
        if (count > 0) changes.update { it + 1 }
    }

    companion object {
        private var instance: MessageDrafts? = null
        val writes = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

        @Synchronized
        fun open(context: Context): MessageDrafts = instance ?: MessageDrafts(context.applicationContext).also { instance = it }
    }
}

internal fun NewChatDraft.encodeFields(): String {
    if (recipient.isEmpty() && phoneNumber.isEmpty() && message.isEmpty()) return ""
    return JSONObject().put("recipient", recipient).put("number", phoneNumber).put("message", message).toString()
}

internal fun decodeNewDraft(saved: String): NewChatDraft {
    if (saved.isEmpty()) return NewChatDraft()
    val payload = JSONObject(saved)
    return NewChatDraft(payload.getString("recipient"), payload.getString("number"), payload.getString("message"))
}
