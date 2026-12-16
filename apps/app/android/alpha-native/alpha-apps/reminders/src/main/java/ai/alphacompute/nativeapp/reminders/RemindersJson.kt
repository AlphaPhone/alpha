package ai.alphacompute.nativeapp.reminders

import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec

internal sealed interface RJsonValue {
    data class Obj(val entries: Map<String, RJsonValue>) : RJsonValue
    data class Arr(val items: List<RJsonValue>) : RJsonValue
    data class Str(val value: String) : RJsonValue
    data class Num(val raw: String) : RJsonValue {
        fun asLong(): Long? = raw.toLongOrNull() ?: raw.toDoubleOrNull()?.toLong()
        fun asInt(): Int? = raw.toIntOrNull() ?: raw.toDoubleOrNull()?.toInt()
    }
    data class Bool(val value: Boolean) : RJsonValue
    data object Null : RJsonValue
}

internal object RemindersJsonParser {
    fun parse(input: String?): RJsonValue? {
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

        fun readValue(): RJsonValue? {
            skipWs()
            if (pos >= s.length) return null
            return when (s[pos]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()?.let { RJsonValue.Str(it) }
                't' -> if (s.startsWith("true", pos)) { pos += 4; RJsonValue.Bool(true) } else null
                'f' -> if (s.startsWith("false", pos)) { pos += 5; RJsonValue.Bool(false) } else null
                'n' -> if (s.startsWith("null", pos)) { pos += 4; RJsonValue.Null } else null
                '-', in '0'..'9' -> readNumber()
                else -> null
            }
        }

        private fun readObject(): RJsonValue.Obj? {
            pos += 1
            val map = LinkedHashMap<String, RJsonValue>()
            skipWs()
            if (pos < s.length && s[pos] == '}') {
                pos += 1
                return RJsonValue.Obj(map)
            }
            while (pos < s.length) {
                skipWs()
                if (pos >= s.length || s[pos] != '"') return null
                val key = readString() ?: return null
                skipWs()
                if (pos >= s.length || s[pos] != ':') return null
                pos += 1
                val value = readValue() ?: return null
                if (map.put(key, value) != null) return null
                skipWs()
                if (pos >= s.length) return null
                when (s[pos]) {
                    ',' -> pos += 1
                    '}' -> {
                        pos += 1
                        return RJsonValue.Obj(map)
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun readArray(): RJsonValue.Arr? {
            pos += 1
            val list = ArrayList<RJsonValue>()
            skipWs()
            if (pos < s.length && s[pos] == ']') {
                pos += 1
                return RJsonValue.Arr(list)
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
                        return RJsonValue.Arr(list)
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

        private fun readNumber(): RJsonValue.Num? {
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
            return RJsonValue.Num(s.substring(start, pos))
        }
    }
}

private fun RJsonValue.Obj.str(key: String): String? = (entries[key] as? RJsonValue.Str)?.value
private fun RJsonValue.Obj.int(key: String): Int? = (entries[key] as? RJsonValue.Num)?.asInt()
private fun RJsonValue.Obj.long(key: String): Long? = (entries[key] as? RJsonValue.Num)?.asLong()
private fun RJsonValue.Obj.bool(key: String): Boolean? = (entries[key] as? RJsonValue.Bool)?.value
private fun RJsonValue.Obj.arr(key: String): List<RJsonValue> = (entries[key] as? RJsonValue.Arr)?.items.orEmpty()
private fun RJsonValue.Obj.obj(key: String): RJsonValue.Obj? = entries[key] as? RJsonValue.Obj

object RemindersJsonCodec {
    fun encodeHistory(history: List<ReminderCompletion>) = history.joinToString(prefix = "[", postfix = "]") {
        """{"revision":${it.revision},"dueAtMs":${it.dueAtMs},"completedAtMs":${it.completedAtMs},"skippedDates":${it.skippedDates}}"""
    }

    fun decodeHistory(raw: String): List<ReminderCompletion>? = parseHistory(RemindersJsonParser.parse(raw))

    private fun parseHistory(value: RJsonValue?): List<ReminderCompletion>? {
        val rows = (value as? RJsonValue.Arr)?.items ?: return null
        if (rows.size > 32) return null
        return rows.map { entry ->
            val row = entry as? RJsonValue.Obj ?: return null
            fun number(key: String) = (row.entries[key] as? RJsonValue.Num)?.raw?.toLongOrNull()
            val revision = number("revision")?.takeIf { it in 1L..Int.MAX_VALUE.toLong() } ?: return null
            val due = number("dueAtMs")?.takeIf { it in -86_400_000L..253402387199999L } ?: return null
            val done = number("completedAtMs")?.takeIf { it in 0L..253402387199999L } ?: return null
            val skipped = if ("skippedDates" !in row.entries) 0L else
                number("skippedDates")?.takeIf { it in 0L..Int.MAX_VALUE.toLong() } ?: return null
            ReminderCompletion(revision.toInt(), due, done, skipped.toInt())
        }
    }

    fun serializeSubtasks(subtasks: List<ReminderSubtask>): String {
        if (subtasks.isEmpty()) return "[]"
        return subtasks.joinToString(prefix = "[", postfix = "]") { sub ->
            """{"id":"${BinderJsonCodec.escape(sub.id)}","title":"${BinderJsonCodec.escape(sub.title)}","done":${sub.done}}"""
        }
    }

    fun deserializeSubtasks(raw: String?): List<ReminderSubtask> {
        val arr = RemindersJsonParser.parse(raw) as? RJsonValue.Arr ?: return emptyList()
        return arr.items.mapNotNull { entry ->
            val obj = entry as? RJsonValue.Obj ?: return@mapNotNull null
            val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val title = obj.str("title") ?: ""
            ReminderSubtask(id = id, title = title, done = obj.bool("done") ?: false)
        }
    }

    // spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
    private fun RJsonValue.Obj.calendarRow(done: Boolean): Boolean {
        fun integer(key: String) = (entries[key] as? RJsonValue.Num)?.raw?.toIntOrNull()
        val stamp = entries["completedAtMs"]
        val validCompletion = if (done) (stamp as? RJsonValue.Num)?.raw?.toLongOrNull()?.let { it >= 0L } == true
            else stamp === RJsonValue.Null
        return integer("revision")?.let { it > 0 } == true && bool("completed") == done &&
            validCompletion && str("dueDate") != null &&
            (entries["dueMinute"] === RJsonValue.Null || integer("dueMinute") != null) &&
            (entries["alertMinutes"] === RJsonValue.Null || integer("alertMinutes") != null) &&
            (entries["notifiedAtMs"] === RJsonValue.Null || (entries["notifiedAtMs"] as? RJsonValue.Num)?.raw?.toLongOrNull() != null)
    }

    // The general importer tolerates missing optional fields. Calendar requires the actual saved fields.
    private fun RJsonValue.Obj.confirmedRow(done: Boolean): Boolean {
        val checks = entries["subtasks"] as? RJsonValue.Arr ?: return false
        return calendarRow(done) && str("notes") != null && !str("listId").isNullOrBlank() &&
            bool("flagged") != null && ReminderPriority.entries.any { it.wire == str("priority") } &&
            ReminderRecurrence.entries.any { it.wire == str("recurrence") } &&
            (entries["agentTaskId"] === RJsonValue.Null || !str("agentTaskId").isNullOrBlank()) &&
            listOf("createdAtMs", "updatedAtMs").all { (entries[it] as? RJsonValue.Num)?.raw?.toLongOrNull() != null } &&
            checks.items.all { it is RJsonValue.Obj && !it.str("id").isNullOrBlank() &&
                it.str("title") != null && it.bool("done") != null }
    }

    internal fun calendarReceipt(root: RJsonValue.Obj): Boolean {
        val row = root.obj("item") ?: return false
        val done = row.bool("completed") ?: return false
        if ("error" in root.entries || !row.confirmedRow(done)) return false
        val snapshot = root.obj("snapshot") ?: return false
        if ("error" in snapshot.entries) return false
        val task = row.str("agentTaskId")
        if (task != null && RJsonValue.Str(task) in snapshot.arr("deletedAgentTaskIds")) return false
        return snapshot.arr("items").singleOrNull { it is RJsonValue.Obj && it.str("id") == row.str("id") } == row
    }

    fun parseSnapshot(json: String?, calendarId: String? = null, completed: Boolean = false): RemindersSnapshot? {
        val root = RemindersJsonParser.parse(json) as? RJsonValue.Obj ?: return null
        val target = root.obj("snapshot") ?: root
        if (calendarId != null) {
            if ("error" in root.entries || "error" in target.entries ||
                "snapshot" in root.entries && root.obj("snapshot") == null) return null
            val row = target.arr("items").singleOrNull { it is RJsonValue.Obj && it.str("id") == calendarId }
            if (row !is RJsonValue.Obj || !row.confirmedRow(completed) ||
                "item" in root.entries && root.entries["item"] != row) return null
        }
        return parseSnapshotObject(target)
    }

    private fun parseSnapshotObject(target: RJsonValue.Obj): RemindersSnapshot? {
        val version = (target.entries["version"] as? RJsonValue.Num)?.raw?.toIntOrNull()?.takeIf { it >= 0 } ?: return null
        val updated = (target.entries["updatedAtMs"] as? RJsonValue.Num)?.raw?.toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val rawLists = (target.entries["lists"] as? RJsonValue.Arr)?.items ?: return null
        val rawItems = (target.entries["items"] as? RJsonValue.Arr)?.items ?: return null
        val lists = rawLists.map { parseList(it as? RJsonValue.Obj) ?: return null }
        val items = rawItems.map { parseItem(it as? RJsonValue.Obj) ?: return null }
        if (lists.distinctBy { it.id }.size != lists.size || items.distinctBy { it.id }.size != items.size) return null
        val deleted = target.entries["deletedAgentTaskIds"]
        if (deleted != null && deleted !is RJsonValue.Arr) return null
        val deletedTaskIds = target.arr("deletedAgentTaskIds").map {
            (it as? RJsonValue.Str)?.value?.takeIf(String::isNotBlank) ?: return null
        }
        return RemindersSnapshot(version, updated, lists, items, deletedTaskIds)
    }

    fun parseItemResponse(json: String?, snooze: Boolean = false): Pair<ReminderItem?, RemindersSnapshot?> {
        val root = RemindersJsonParser.parse(json) as? RJsonValue.Obj ?: return null to null
        val row = root.obj("item")
        val snapshot = root.obj("snapshot")
        if (snooze && (row == null || row.bool("completed") != false ||
                row.entries["notifiedAtMs"] !== RJsonValue.Null || !calendarReceipt(root))
        ) return null to null
        return parseItem(row) to snapshot?.let(::parseSnapshotObject)
    }

    fun parseScheduledTasks(json: String?): List<ScheduledReminderTask> {
        val root = RemindersJsonParser.parse(json) as? RJsonValue.Obj ?: return emptyList()
        return root.arr("tasks").mapNotNull { elem ->
            val obj = elem as? RJsonValue.Obj ?: return@mapNotNull null
            val taskId = obj.str("taskId")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val kind = obj.str("kind").orEmpty()
            val ownerVisible = obj.bool("ownerVisible") ?: return@mapNotNull null
            val stateObj = obj.obj("state")
            val triggerObj = obj.obj("trigger")
            val atIso = when (val value = triggerObj?.entries?.get("atIso")) {
                null, RJsonValue.Null -> null
                is RJsonValue.Str -> value.value
                else -> return@mapNotNull null
            }
            val metaObj = obj.obj("metadata")
            val title = metaObj?.str("title")?.takeIf { it.isNotBlank() }
                ?: obj.str("promptInstructions")?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            ScheduledReminderTask(
                taskId = taskId,
                kind = kind,
                ownerVisible = ownerVisible,
                title = title,
                notes = metaObj?.str("body").orEmpty(),
                status = stateObj?.str("status")?.lowercase() ?: return@mapNotNull null,
                triggerAtIso = atIso,
                alphaReminderId = metaObj?.str("alphaReminderId"),
                listId = metaObj?.str("listId"),
                priority = ReminderPriority.fromWire(metaObj?.str("priority")),
            )
        }
    }

    fun encodeCreateItemBody(item: ReminderItem, createOnly: Boolean = true): String = buildString {
        append('{')
        append(""""id":"${BinderJsonCodec.escape(item.id)}"""")
        append(""","listId":"${BinderJsonCodec.escape(item.listId)}"""")
        append(""","title":"${BinderJsonCodec.escape(item.title)}"""")
        append(""","notes":"${BinderJsonCodec.escape(item.notes)}"""")
        append(""","dueDate":${nullableString(item.dueDate)}""")
        append(""","dueMinute":${item.dueMinute?.toString() ?: "null"}""")
        append(""","alertMinutes":${item.alertMinutes?.toString() ?: "null"}""")
        append(""","recurrence":"${item.recurrence.wire}"""")
        append(""","priority":"${item.priority.wire}"""")
        append(""","flagged":${item.flagged}""")
        append(""","subtasks":${serializeSubtasks(item.subtasks)}""")
        if (createOnly) {
            append(""","createOnly":true""")
        }
        append('}')
    }

    fun encodeUpdateItemBody(item: ReminderItem, expectedRevision: Int? = null): String = buildString {
        append('{')
        append(""""listId":"${BinderJsonCodec.escape(item.listId)}"""")
        append(""","title":"${BinderJsonCodec.escape(item.title)}"""")
        append(""","notes":"${BinderJsonCodec.escape(item.notes)}"""")
        append(""","dueDate":${nullableString(item.dueDate)}""")
        append(""","dueMinute":${item.dueMinute?.toString() ?: "null"}""")
        append(""","alertMinutes":${item.alertMinutes?.toString() ?: "null"}""")
        append(""","recurrence":"${item.recurrence.wire}"""")
        append(""","priority":"${item.priority.wire}"""")
        append(""","flagged":${item.flagged}""")
        append(""","subtasks":${serializeSubtasks(item.subtasks)}""")
        append(""","completed":${item.completed}""")
        if (expectedRevision != null && expectedRevision >= 1) {
            append(""","expectedRevision":$expectedRevision""")
        }
        append('}')
    }

    fun encodeSnoozeBody(minutes: Int, snoozedUntilMs: Long): String =
        """{"minutes":$minutes,"untilMs":$snoozedUntilMs,"snoozedUntilMs":$snoozedUntilMs}"""

    fun encodeRestoreBody(item: ReminderItem): String = buildString {
        append("""{"item":{""")
        append(""""id":"${BinderJsonCodec.escape(item.id)}"""")
        append(""","listId":"${BinderJsonCodec.escape(item.listId)}"""")
        append(""","title":"${BinderJsonCodec.escape(item.title)}"""")
        append(""","notes":"${BinderJsonCodec.escape(item.notes)}"""")
        append(""","dueDate":${nullableString(item.dueDate)}""")
        append(""","dueMinute":${item.dueMinute?.toString() ?: "null"}""")
        append(""","alertMinutes":${item.alertMinutes?.toString() ?: "null"}""")
        append(""","recurrence":"${item.recurrence.wire}"""")
        append(""","priority":"${item.priority.wire}"""")
        append(""","flagged":${item.flagged}""")
        append(""","subtasks":${serializeSubtasks(item.subtasks)}""")
        append(""","completed":${item.completed}""")
        append(""","completedAtMs":${item.completedAtMs?.toString() ?: "null"}""")
        if (item.history.isNotEmpty()) append(""","history":${encodeHistory(item.history)}""")
        append(""","snoozedUntilMs":${item.snoozedUntilMs?.toString() ?: "null"}""")
        append(""","notifiedAtMs":${item.notifiedAtMs?.toString() ?: "null"}""")
        append(""","agentTaskId":${nullableString(item.agentTaskId)}""")
        append(""","revision":${item.revision}""")
        append(""","createdAtMs":${item.createdAtMs}""")
        append(""","updatedAtMs":${item.updatedAtMs}""")
        append("}}")
    }

    fun encodeCreateListBody(list: ReminderList): String =
        """{"id":"${BinderJsonCodec.escape(list.id)}","name":"${BinderJsonCodec.escape(list.name)}","color":"${BinderJsonCodec.escape(list.color)}","icon":"${BinderJsonCodec.escape(list.icon)}"}"""

    fun encodeUpdateListBody(list: ReminderList): String =
        """{"name":"${BinderJsonCodec.escape(list.name)}","color":"${BinderJsonCodec.escape(list.color)}","icon":"${BinderJsonCodec.escape(list.icon)}"}"""

    private fun parseList(obj: RJsonValue.Obj?): ReminderList? {
        if (obj == null) return null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val name = obj.str("name")?.takeIf { it.isNotBlank() } ?: return null
        return ReminderList(
            id = id,
            name = name,
            color = obj.str("color") ?: "accent",
            icon = obj.str("icon") ?: "list",
            isDefault = obj.bool("isDefault") ?: (id == DEFAULT_REMINDER_LIST_ID),
            order = obj.int("order") ?: 0,
            createdAtMs = obj.long("createdAtMs") ?: 0L,
            updatedAtMs = obj.long("updatedAtMs") ?: 0L,
        )
    }

    private fun parseItem(obj: RJsonValue.Obj?): ReminderItem? {
        if (obj == null) return null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val title = obj.str("title")?.takeIf { it.isNotBlank() } ?: return null
        val dueDate = when (val value = obj.entries["dueDate"]) {
            null, RJsonValue.Null -> null
            is RJsonValue.Str -> ReminderTimeMath.parseCivilDate(value.value)?.toString() ?: return null
            else -> return null
        }
        val dueMinute = when (val value = obj.entries["dueMinute"]) {
            null, RJsonValue.Null -> null
            is RJsonValue.Num -> value.raw.toIntOrNull()?.takeIf { it in 0..1439 } ?: return null
            else -> return null
        }
        if (dueMinute != null && dueDate == null) return null
        val snoozedUntilMs = when (val value = obj.entries["snoozedUntilMs"]) {
            null, RJsonValue.Null -> null
            is RJsonValue.Num -> value.raw.toLongOrNull()?.takeIf(ReminderTimeMath::isValidSnooze) ?: return null
            else -> return null
        }
        val subtasks = obj.arr("subtasks").mapNotNull { entry ->
            val subObj = entry as? RJsonValue.Obj ?: return@mapNotNull null
            val subId = subObj.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val subTitle = subObj.str("title") ?: ""
            ReminderSubtask(id = subId, title = subTitle, done = subObj.bool("done") ?: false)
        }
        return ReminderItem(
            id = id,
            listId = obj.str("listId")?.takeIf { it.isNotBlank() } ?: DEFAULT_REMINDER_LIST_ID,
            title = title,
            notes = obj.str("notes") ?: "",
            dueDate = dueDate,
            dueMinute = dueMinute,
            alertMinutes = obj.int("alertMinutes"),
            recurrence = ReminderRecurrence.fromWire(obj.str("recurrence")),
            priority = ReminderPriority.fromWire(obj.str("priority")),
            flagged = obj.bool("flagged") ?: false,
            subtasks = subtasks,
            completed = obj.bool("completed") ?: false,
            completedAtMs = obj.long("completedAtMs"),
            history = if ("history" in obj.entries) parseHistory(obj.entries["history"]) ?: return null else emptyList(),
            snoozedUntilMs = snoozedUntilMs,
            notifiedAtMs = obj.long("notifiedAtMs"),
            agentTaskId = obj.str("agentTaskId")?.takeIf { it.isNotBlank() },
            revision = (obj.int("revision") ?: 1).coerceAtLeast(1),
            createdAtMs = obj.long("createdAtMs") ?: 0L,
            updatedAtMs = obj.long("updatedAtMs") ?: 0L,
        )
    }

    private fun nullableString(value: String?): String =
        if (value == null) "null" else "\"${BinderJsonCodec.escape(value)}\""
}
