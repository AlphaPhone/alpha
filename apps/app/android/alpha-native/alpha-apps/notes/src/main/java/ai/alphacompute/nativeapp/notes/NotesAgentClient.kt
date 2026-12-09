package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

object NotesApiRoutes {
    const val STATE = "/api/notes/state"
    const val INTERACT = "/api/notes/interact"
    const val TRASH_ERASE = "/api/notes/trash/erase"
}

data class TrashedNoteEntry(
    val note: NoteEntry,
    val deletedAtIso: String,
)

data class NotesRemoteSnapshot(
    val notes: List<NoteEntry>,
    val revision: Int,
    val trash: List<TrashedNoteEntry> = emptyList(),
    val discoveredFolders: Map<String, String> = emptyMap(),
)

data class NotesInteractOutcome(
    val ok: Boolean,
    val conflict: Boolean = false,
    val notFound: Boolean = false,
    val status: Int = 0,
    val note: NoteEntry? = null,
    val snapshot: NotesRemoteSnapshot? = null,
    val error: String? = null,
)

internal sealed interface NJsonValue {
    data class Obj(val entries: Map<String, NJsonValue>) : NJsonValue
    data class Arr(val items: List<NJsonValue>) : NJsonValue
    data class Str(val value: String) : NJsonValue
    data class Num(val raw: String) : NJsonValue {
        fun asLong(): Long? = raw.toLongOrNull() ?: raw.toDoubleOrNull()?.toLong()
        fun asInt(): Int? = raw.toIntOrNull() ?: raw.toDoubleOrNull()?.toInt()
    }
    data class Bool(val value: Boolean) : NJsonValue
    data object Null : NJsonValue
}

internal object NotesJsonParser {
    fun parse(input: String?): NJsonValue? {
        if (input.isNullOrBlank()) return null
        val cursor = Cursor(input)
        val parsed = cursor.readValue() ?: return null
        cursor.skipWs()
        return if (cursor.pos == input.length) parsed else null
    }

    private class Cursor(private val s: String) {
        var pos: Int = 0

        fun skipWs() {
            while (pos < s.length && s[pos].isWhitespace()) pos += 1
        }

        fun readValue(): NJsonValue? {
            skipWs()
            if (pos >= s.length) return null
            return when (s[pos]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()?.let { NJsonValue.Str(it) }
                't' -> if (s.startsWith("true", pos)) { pos += 4; NJsonValue.Bool(true) } else null
                'f' -> if (s.startsWith("false", pos)) { pos += 5; NJsonValue.Bool(false) } else null
                'n' -> if (s.startsWith("null", pos)) { pos += 4; NJsonValue.Null } else null
                '-', in '0'..'9' -> readNumber()
                else -> null
            }
        }

        private fun readObject(): NJsonValue.Obj? {
            pos += 1
            val map = LinkedHashMap<String, NJsonValue>()
            skipWs()
            if (pos < s.length && s[pos] == '}') {
                pos += 1
                return NJsonValue.Obj(map)
            }
            while (pos < s.length) {
                skipWs()
                if (pos >= s.length || s[pos] != '"') return null
                val key = readString() ?: return null
                skipWs()
                if (pos >= s.length || s[pos] != ':') return null
                pos += 1
                val value = readValue() ?: return null
                map[key] = value
                skipWs()
                if (pos >= s.length) return null
                when (s[pos]) {
                    ',' -> pos += 1
                    '}' -> {
                        pos += 1
                        return NJsonValue.Obj(map)
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun readArray(): NJsonValue.Arr? {
            pos += 1
            val list = ArrayList<NJsonValue>()
            skipWs()
            if (pos < s.length && s[pos] == ']') {
                pos += 1
                return NJsonValue.Arr(list)
            }
            while (pos < s.length) {
                val value = readValue() ?: return null
                list += value
                skipWs()
                if (pos >= s.length) return null
                when (s[pos]) {
                    ',' -> pos += 1
                    ']' -> {
                        pos += 1
                        return NJsonValue.Arr(list)
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun readString(): String? {
            if (pos >= s.length || s[pos] != '"') return null
            pos += 1
            val sb = StringBuilder()
            while (pos < s.length) {
                val ch = s[pos]
                if (ch == '"') {
                    pos += 1
                    return sb.toString()
                }
                if (ch == '\\') {
                    pos += 1
                    if (pos >= s.length) return null
                    when (val esc = s[pos]) {
                        '"', '\\', '/' -> { sb.append(esc); pos += 1 }
                        'b' -> { sb.append('\b'); pos += 1 }
                        'f' -> { sb.append('\u000C'); pos += 1 }
                        'n' -> { sb.append('\n'); pos += 1 }
                        'r' -> { sb.append('\r'); pos += 1 }
                        't' -> { sb.append('\t'); pos += 1 }
                        'u' -> {
                            if (pos + 4 >= s.length) return null
                            val code = s.substring(pos + 1, pos + 5).toIntOrNull(16) ?: return null
                            sb.append(code.toChar())
                            pos += 5
                        }
                        else -> return null
                    }
                } else {
                    sb.append(ch)
                    pos += 1
                }
            }
            return null
        }

        private fun readNumber(): NJsonValue.Num? {
            val start = pos
            if (s[pos] == '-') pos += 1
            var digits = 0
            while (pos < s.length && s[pos] in '0'..'9') {
                pos += 1
                digits += 1
            }
            if (digits == 0) return null
            if (pos < s.length && s[pos] == '.') {
                pos += 1
                while (pos < s.length && s[pos] in '0'..'9') pos += 1
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                pos += 1
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos += 1
                while (pos < s.length && s[pos] in '0'..'9') pos += 1
            }
            return NJsonValue.Num(s.substring(start, pos))
        }
    }
}

private fun NJsonValue.Obj.str(key: String): String? = (entries[key] as? NJsonValue.Str)?.value
private fun NJsonValue.Obj.int(key: String): Int? = (entries[key] as? NJsonValue.Num)?.asInt()
private fun NJsonValue.Obj.long(key: String): Long? = (entries[key] as? NJsonValue.Num)?.asLong()
private fun NJsonValue.Obj.bool(key: String): Boolean? = (entries[key] as? NJsonValue.Bool)?.value
private fun NJsonValue.Obj.arr(key: String): List<NJsonValue> = (entries[key] as? NJsonValue.Arr)?.items.orEmpty()
private fun NJsonValue.Obj.obj(key: String): NJsonValue.Obj? = entries[key] as? NJsonValue.Obj

object NotesJsonCodec {
    private val dateFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.US)

    fun parseStateResponse(
        json: String?,
        nowEpochSec: Long = System.currentTimeMillis() / 1_000L,
    ): NotesRemoteSnapshot? {
        val root = NotesJsonParser.parse(json) as? NJsonValue.Obj ?: return null
        val target = root.obj("data") ?: root.obj("state") ?: root
        return parseSnapshotObj(target, nowEpochSec)
    }

    fun parseInteractResponse(
        json: String?,
        nowEpochSec: Long = System.currentTimeMillis() / 1_000L,
    ): Pair<NoteEntry?, NotesRemoteSnapshot?> {
        val root = NotesJsonParser.parse(json) as? NJsonValue.Obj ?: return null to null
        val resultObj = root.obj("result") ?: root.obj("data") ?: root
        val dataObj = resultObj.obj("data")
        val noteObj = dataObj?.obj("note") ?: resultObj.obj("note") ?: root.obj("note")
        val stateObj = resultObj.obj("state") ?: dataObj?.obj("state") ?: root.obj("state")
        val parsedNote = noteObj?.let { parseStickyNote(it, nowEpochSec) }
        val parsedSnapshot = stateObj?.let { parseSnapshotObj(it, nowEpochSec) }
        return parsedNote to parsedSnapshot
    }

    fun parseTrashEraseResponse(
        json: String?,
        nowEpochSec: Long = System.currentTimeMillis() / 1_000L,
    ): NotesRemoteSnapshot? {
        val root = NotesJsonParser.parse(json) as? NJsonValue.Obj ?: return null
        val dataObj = root.obj("data") ?: root
        val stateObj = dataObj.obj("state") ?: return null
        return parseSnapshotObj(stateObj, nowEpochSec)
    }

    fun encodeStringSet(values: Set<String>): String {
        if (values.isEmpty()) return "[]"
        return values.sorted().joinToString(prefix = "[", postfix = "]") {
            "\"${BinderJsonCodec.escape(it)}\""
        }
    }

    fun decodeStringSet(raw: String?): Set<String> {
        val arr = NotesJsonParser.parse(raw) as? NJsonValue.Arr ?: return emptySet()
        return arr.items.mapNotNull { (it as? NJsonValue.Str)?.value?.takeIf(String::isNotBlank) }.toSet()
    }

    fun composeNoteContent(note: NoteEntry): String {
        val title = note.title.trim()
        val body = note.body
        return when {
            title.isNotEmpty() && body.isNotEmpty() -> "$title\n$body"
            title.isNotEmpty() -> title
            body.isNotEmpty() -> body
            else -> "Untitled"
        }
    }

    fun encodeCreateNoteBody(note: NoteEntry, creationId: String): String = buildString {
        append("""{"capability":"create-note","params":{""")
        append(""""content":"${BinderJsonCodec.escape(composeNoteContent(note))}"""")
        append(""","color":"${tintToStickyColor(note.tint)}"""")
        append(""","format":${encodeNoteFormat(note)}""")
        append(""","creationId":"${BinderJsonCodec.escape(creationId)}"""")
        append(""","forceNew":true""")
        append("}}")
    }

    fun encodeUpdateNoteBody(note: NoteEntry, expectedRevision: Int?): String = buildString {
        append("""{"capability":"update-note","params":{""")
        append(""""id":"${BinderJsonCodec.escape(note.id)}"""")
        append(""","content":"${BinderJsonCodec.escape(composeNoteContent(note))}"""")
        append(""","color":"${tintToStickyColor(note.tint)}"""")
        append(""","format":${encodeNoteFormat(note)}""")
        if (expectedRevision != null && expectedRevision >= 0) {
            append(""","expectedRevision":$expectedRevision""")
        }
        append("}}")
    }

    fun encodeDeleteNoteBody(noteId: String, expectedRevision: Int?): String = buildString {
        append("""{"capability":"delete-note","params":{""")
        append(""""id":"${BinderJsonCodec.escape(noteId)}"""")
        if (expectedRevision != null && expectedRevision >= 0) {
            append(""","expectedRevision":$expectedRevision""")
        }
        append("}}")
    }

    fun encodeRestoreNoteBody(
        noteId: String,
        expectedRevision: Int?,
        deletedAtIso: String? = null,
    ): String = buildString {
        append("""{"capability":"restore-note","params":{""")
        append(""""id":"${BinderJsonCodec.escape(noteId)}"""")
        if (!deletedAtIso.isNullOrBlank()) {
            append(""","deletedAt":"${BinderJsonCodec.escape(deletedAtIso)}"""")
        }
        if (expectedRevision != null && expectedRevision >= 0) {
            append(""","expectedRevision":$expectedRevision""")
        }
        append("}}")
    }

    fun encodeEraseTrashEntryBody(noteId: String, deletedAtIso: String, expectedRevision: Int): String =
        """{"scope":"entry","id":"${BinderJsonCodec.escape(noteId)}","deletedAt":"${BinderJsonCodec.escape(deletedAtIso)}","expectedRevision":$expectedRevision}"""

    fun encodeEraseAllTrashBody(expectedRevision: Int): String =
        """{"scope":"all","expectedRevision":$expectedRevision}"""

    private fun parseSnapshotObj(obj: NJsonValue.Obj, nowEpochSec: Long): NotesRemoteSnapshot? {
        if ("notes" !in obj.entries) return null
        val discoveredFolders = LinkedHashMap<String, String>()
        obj.arr("folders").forEach { entry ->
            val folderObj = entry as? NJsonValue.Obj ?: return@forEach
            val folderId = NotesDbSchema.normalizeStoredFolderId(folderObj.str("id")) ?: return@forEach
            val folderName = NoteFolderRules.normalizeName(folderObj.str("name")) ?: return@forEach
            discoveredFolders[folderId] = folderName
        }
        val notes = obj.arr("notes").mapNotNull { entry ->
            val noteObj = entry as? NJsonValue.Obj ?: return@mapNotNull null
            parseStickyNote(noteObj, nowEpochSec, discoveredFolders)
        }
        val trash = obj.arr("trash").mapNotNull { entry ->
            val trashObj = entry as? NJsonValue.Obj ?: return@mapNotNull null
            val noteObj = trashObj.obj("note") ?: return@mapNotNull null
            val note = parseStickyNote(noteObj, nowEpochSec) ?: return@mapNotNull null
            val deletedAt = trashObj.str("deletedAt").orEmpty()
            TrashedNoteEntry(note = note, deletedAtIso = deletedAt)
        }
        val revision = obj.int("revision") ?: 0
        return NotesRemoteSnapshot(
            notes = notes,
            revision = revision,
            trash = trash,
            discoveredFolders = discoveredFolders,
        )
    }

    private fun parseStickyNote(
        obj: NJsonValue.Obj,
        nowEpochSec: Long,
        discoveredFolders: MutableMap<String, String>? = null,
    ): NoteEntry? {
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val title = obj.str("title").orEmpty()
        val rawBody = obj.str("body").orEmpty()
        val normalizedBody = if (title.isNotEmpty() && rawBody.startsWith("\n")) rawBody.drop(1) else rawBody
        val formatObj = obj.obj("format")
        val formatKind = formatObj?.str("kind")?.lowercase(Locale.ROOT) ?: "text"
        val formatData = formatObj?.obj("data")

        val isPinned = formatData?.bool("pinned") ?: false
        val tint = formatData?.str("tint")?.let(NotesDbSchema::parseTint)
            ?: stickyColorToTint(obj.str("color"))
        val folderId = NotesDbSchema.normalizeStoredFolderId(
            formatData?.str("folderId") ?: obj.str("folderId"),
        )
        if (folderId != null && discoveredFolders != null && folderId !in discoveredFolders) {
            val remoteName = NoteFolderRules.normalizeName(
                formatData?.str("folderName") ?: obj.str("folderName"),
            )
            if (remoteName != null) {
                discoveredFolders[folderId] = remoteName
            }
        }

        val checklist = if (formatKind == "list") {
            formatData?.arr("items").orEmpty().mapIndexedNotNull { index, elem ->
                val itemObj = elem as? NJsonValue.Obj ?: return@mapIndexedNotNull null
                val text = itemObj.str("t") ?: itemObj.str("text") ?: return@mapIndexedNotNull null
                val itemId = itemObj.str("id")?.takeIf { it.isNotBlank() } ?: "$id:$index"
                val checked = itemObj.bool("done") ?: itemObj.bool("checked") ?: false
                ChecklistItem(id = itemId, text = text, checked = checked)
            }
        } else {
            emptyList()
        }

        val effectiveBody = when {
            normalizedBody.isNotBlank() -> normalizedBody
            formatKind == "link" -> buildLinkBody(formatData)
            formatKind == "voice" -> buildVoiceBody(formatData)
            else -> normalizedBody
        }

        val updatedEpochSec = parseTimestampEpochSec(formatData, obj) ?: nowEpochSec
        val editedLabel = formatEditedLabel(updatedEpochSec, nowEpochSec)

        return NoteEntry(
            id = id,
            title = title,
            body = effectiveBody,
            checklist = checklist,
            isPinned = isPinned,
            tint = tint,
            updatedEpochSec = updatedEpochSec,
            editedLabel = editedLabel,
            folderId = folderId,
        )
    }

    private fun buildLinkBody(data: NJsonValue.Obj?): String {
        if (data == null) return ""
        val parts = mutableListOf<String>()
        data.str("url")?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
        val clips = data.arr("clips").mapNotNull { (it as? NJsonValue.Str)?.value?.trim()?.takeIf(String::isNotEmpty) }
        if (clips.isNotEmpty()) {
            parts += clips.joinToString("\n\n")
        }
        return parts.joinToString("\n\n")
    }

    private fun buildVoiceBody(data: NJsonValue.Obj?): String {
        if (data == null) return ""
        val audioTranscript = data.obj("audio")?.str("transcript")?.trim().orEmpty()
        if (audioTranscript.isNotEmpty()) return audioTranscript
        val lines = data.arr("lines").mapNotNull { elem ->
            val lineObj = elem as? NJsonValue.Obj ?: return@mapNotNull null
            lineObj.str("t")?.trim()?.takeIf { it.isNotEmpty() }
        }
        if (lines.isNotEmpty()) return lines.joinToString("\n")
        val summary = data.arr("summary").mapNotNull { (it as? NJsonValue.Str)?.value?.trim()?.takeIf(String::isNotEmpty) }
        return summary.joinToString("\n")
    }

    private fun parseTimestampEpochSec(formatData: NJsonValue.Obj?, noteObj: NJsonValue.Obj): Long? {
        val modifiedNum = formatData?.long("modifiedAt")
        if (modifiedNum != null && modifiedNum > 0L) {
            return if (modifiedNum > 10_000_000_000L) modifiedNum / 1_000L else modifiedNum
        }
        val modifiedStr = formatData?.str("modifiedAt")
        parseIsoEpochSec(modifiedStr)?.let { return it }
        parseIsoEpochSec(noteObj.str("updatedAt"))?.let { return it }
        parseIsoEpochSec(noteObj.str("createdAt"))?.let { return it }
        return null
    }

    private fun parseIsoEpochSec(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        return runCatching { Instant.parse(raw.trim()).epochSecond }.getOrNull()
    }

    private fun formatEditedLabel(updatedEpochSec: Long, nowEpochSec: Long): String {
        val delta = (nowEpochSec - updatedEpochSec).coerceAtLeast(0L)
        return when {
            delta < 120L -> "Edited just now"
            delta < 86_400L -> "Edited today"
            else -> {
                val formatted = runCatching {
                    Instant.ofEpochSecond(updatedEpochSec)
                        .atZone(ZoneId.systemDefault())
                        .toLocalDate()
                        .format(dateFormatter)
                }.getOrNull()
                if (formatted != null) "Edited $formatted" else "Synced"
            }
        }
    }

    private fun encodeNoteFormat(note: NoteEntry): String = buildString {
        val kind = if (note.checklist.isNotEmpty()) "list" else "text"
        append("""{"kind":"$kind","data":{"pinned":${note.isPinned},"tint":"${note.tint.name}"""")
        val normalizedFolderId = NotesDbSchema.normalizeStoredFolderId(note.folderId)
        if (normalizedFolderId != null) {
            append(""","folderId":"${BinderJsonCodec.escape(normalizedFolderId)}"""")
        }
        if (note.checklist.isNotEmpty()) {
            append(""","items":[""")
            note.checklist.forEachIndexed { index, item ->
                if (index > 0) append(',')
                append("""{"id":"${BinderJsonCodec.escape(item.id)}","t":"${BinderJsonCodec.escape(item.text)}","done":${item.checked}}""")
            }
            append(']')
        }
        append("}}")
    }

    private fun tintToStickyColor(tint: NoteTint): String = when (tint) {
        NoteTint.SAGE -> "green"
        NoteTint.TERRACOTTA -> "rose"
        NoteTint.MIST -> "slate"
        NoteTint.SAND, NoteTint.DEFAULT -> "yellow"
    }

    private fun stickyColorToTint(color: String?): NoteTint = when (color?.trim()?.lowercase(Locale.ROOT)) {
        "green" -> NoteTint.SAGE
        "rose" -> NoteTint.TERRACOTTA
        "slate" -> NoteTint.MIST
        else -> NoteTint.DEFAULT
    }
}

class NotesAgentClient(
    private val probe: BinderBrokerProbe,
    private val nowEpochSecProvider: () -> Long = { System.currentTimeMillis() / 1_000L },
) {
    val isLive: Boolean
        get() = probe.isConnected

    suspend fun fetchState(): NotesRemoteSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("notes-state"),
                method = "GET",
                path = NotesApiRoutes.STATE,
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return NotesJsonCodec.parseStateResponse(resp.bodyJson, nowEpochSecProvider())
    }

    suspend fun createNote(note: NoteEntry, creationId: String): NotesInteractOutcome {
        return sendInteract(
            prefix = "notes-create",
            bodyJson = NotesJsonCodec.encodeCreateNoteBody(note, creationId),
        )
    }

    suspend fun updateNote(note: NoteEntry, expectedRevision: Int?): NotesInteractOutcome {
        return sendInteract(
            prefix = "notes-update",
            bodyJson = NotesJsonCodec.encodeUpdateNoteBody(note, expectedRevision),
        )
    }

    suspend fun deleteNote(noteId: String, expectedRevision: Int?): NotesInteractOutcome {
        return sendInteract(
            prefix = "notes-delete",
            bodyJson = NotesJsonCodec.encodeDeleteNoteBody(noteId, expectedRevision),
        )
    }

    suspend fun restoreNote(
        noteId: String,
        expectedRevision: Int?,
        deletedAtIso: String? = null,
    ): NotesInteractOutcome {
        return sendInteract(
            prefix = "notes-restore",
            bodyJson = NotesJsonCodec.encodeRestoreNoteBody(noteId, expectedRevision, deletedAtIso),
        )
    }

    suspend fun eraseTrashEntry(
        noteId: String,
        deletedAtIso: String,
        expectedRevision: Int,
    ): NotesRemoteSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("notes-erase"),
                method = "POST",
                path = NotesApiRoutes.TRASH_ERASE,
                bodyJson = NotesJsonCodec.encodeEraseTrashEntryBody(noteId, deletedAtIso, expectedRevision),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return NotesJsonCodec.parseTrashEraseResponse(resp.bodyJson, nowEpochSecProvider())
    }

    suspend fun emptyTrash(expectedRevision: Int): NotesRemoteSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("notes-empty"),
                method = "POST",
                path = NotesApiRoutes.TRASH_ERASE,
                bodyJson = NotesJsonCodec.encodeEraseAllTrashBody(expectedRevision),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return NotesJsonCodec.parseTrashEraseResponse(resp.bodyJson, nowEpochSecProvider())
    }

    private suspend fun sendInteract(prefix: String, bodyJson: String): NotesInteractOutcome {
        if (!probe.isConnected) {
            return NotesInteractOutcome(ok = false, error = "Agent offline")
        }
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId(prefix),
                method = "POST",
                path = NotesApiRoutes.INTERACT,
                bodyJson = bodyJson,
            ),
        ) ?: return NotesInteractOutcome(ok = false, error = "Agent did not respond")
        if (!resp.isSuccess) {
            return NotesInteractOutcome(
                ok = false,
                conflict = resp.status == 409,
                notFound = resp.status == 404,
                status = resp.status,
                error = resp.errorMessage ?: "HTTP ${resp.status}",
            )
        }
        val (note, snapshot) = NotesJsonCodec.parseInteractResponse(resp.bodyJson, nowEpochSecProvider())
        return NotesInteractOutcome(
            ok = true,
            status = resp.status,
            note = note,
            snapshot = snapshot,
        )
    }

    private fun nextId(prefix: String): String = "$prefix-${UUID.randomUUID().toString().take(8)}"
}
