package ai.alphacompute.nativeapp.clock

import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

object ClockApiRoutes {
    const val BASE = "/api/alpha/clock"
    const val ALARMS = "/api/alpha/clock/alarms"
    const val TIMERS = "/api/alpha/clock/timers"
    const val WORLD = "/api/alpha/clock/world"

    fun alarm(id: String): String = "$ALARMS/${encodeSegment(id)}"
    fun alarmSnooze(id: String): String = "${alarm(id)}/snooze"
    fun alarmDismiss(id: String): String = "${alarm(id)}/dismiss"
    fun timer(id: String): String = "$TIMERS/${encodeSegment(id)}"
    fun worldCity(id: String): String = "$WORLD/${encodeSegment(id)}"

    private fun encodeSegment(raw: String): String =
        URLEncoder.encode(raw, StandardCharsets.UTF_8.name()).replace("+", "%20")
}

data class ClockRemoteAlarm(
    val id: String,
    val hour: Int,
    val minute: Int,
    val daysMask: Int,
    val label: String,
    val sound: String,
    val vibrate: Boolean,
    val enabled: Boolean,
    val snoozeMinutes: Int,
    val phase: String,
    val fireAtMs: Long?,
    val snoozeUntilMs: Long?,
    val missed: Boolean,
    val revision: Int,
    val updatedAtMs: Long,
)

data class ClockRemoteTimer(
    val id: String,
    val label: String,
    val durationMs: Long,
    val remainingMs: Long,
    val status: String,
    val startedAtMs: Long?,
    val endAtMs: Long?,
    val ringStartedAtMs: Long?,
    val revision: Int,
    val updatedAtMs: Long,
)

data class ClockRemoteWorldCity(
    val id: String,
    val city: String,
    val region: String,
    val timeZone: String,
    val order: Int,
)

data class ClockRemoteStopwatchLap(
    val number: Int,
    val totalMs: Long,
    val splitMs: Long,
)

data class ClockRemoteStopwatch(
    val status: String,
    val startedAtMs: Long?,
    val accumulatedMs: Long,
    val laps: List<ClockRemoteStopwatchLap>,
    val revision: Int,
    val updatedAtMs: Long,
)

data class ClockRemoteSnapshot(
    val version: Int,
    val updatedAtMs: Long,
    val alarms: List<ClockRemoteAlarm>,
    val timers: List<ClockRemoteTimer>,
    val world: List<ClockRemoteWorldCity>,
    val deletedAlarmIds: List<String>,
    val deletedTimerIds: List<String>,
    val stopwatch: ClockRemoteStopwatch? = null,
)

internal sealed interface CJsonValue {
    data class Obj(val entries: Map<String, CJsonValue>) : CJsonValue
    data class Arr(val items: List<CJsonValue>) : CJsonValue
    data class Str(val value: String) : CJsonValue
    data class Num(val raw: String) : CJsonValue {
        fun asLong(): Long? = raw.toLongOrNull() ?: raw.toDoubleOrNull()?.toLong()
        fun asInt(): Int? = raw.toIntOrNull() ?: raw.toDoubleOrNull()?.toInt()
    }
    data class Bool(val value: Boolean) : CJsonValue
    data object Null : CJsonValue
}

internal object ClockJsonParser {
    fun parse(input: String?): CJsonValue? {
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

        fun readValue(): CJsonValue? {
            skipWs()
            if (pos >= s.length) return null
            return when (s[pos]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()?.let { CJsonValue.Str(it) }
                't' -> if (s.startsWith("true", pos)) { pos += 4; CJsonValue.Bool(true) } else null
                'f' -> if (s.startsWith("false", pos)) { pos += 5; CJsonValue.Bool(false) } else null
                'n' -> if (s.startsWith("null", pos)) { pos += 4; CJsonValue.Null } else null
                '-', in '0'..'9' -> readNumber()
                else -> null
            }
        }

        private fun readObject(): CJsonValue.Obj? {
            pos += 1
            val map = LinkedHashMap<String, CJsonValue>()
            skipWs()
            if (pos < s.length && s[pos] == '}') {
                pos += 1
                return CJsonValue.Obj(map)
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
                        return CJsonValue.Obj(map)
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun readArray(): CJsonValue.Arr? {
            pos += 1
            val list = ArrayList<CJsonValue>()
            skipWs()
            if (pos < s.length && s[pos] == ']') {
                pos += 1
                return CJsonValue.Arr(list)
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
                        return CJsonValue.Arr(list)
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

        private fun readNumber(): CJsonValue.Num? {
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
            return CJsonValue.Num(s.substring(start, pos))
        }
    }
}

private fun CJsonValue.Obj.str(key: String): String? = (entries[key] as? CJsonValue.Str)?.value
private fun CJsonValue.Obj.int(key: String): Int? = (entries[key] as? CJsonValue.Num)?.asInt()
private fun CJsonValue.Obj.long(key: String): Long? = (entries[key] as? CJsonValue.Num)?.asLong()
private fun CJsonValue.Obj.bool(key: String): Boolean? = (entries[key] as? CJsonValue.Bool)?.value
private fun CJsonValue.Obj.arr(key: String): List<CJsonValue> = (entries[key] as? CJsonValue.Arr)?.items.orEmpty()
private fun CJsonValue.Obj.obj(key: String): CJsonValue.Obj? = entries[key] as? CJsonValue.Obj

object ClockJsonCodec {
    const val MAX_STOPWATCH_LAPS = 200

    fun parseSnapshot(json: String?, requireFull: Boolean = false): ClockRemoteSnapshot? {
        val root = ClockJsonParser.parse(json) as? CJsonValue.Obj ?: return null
        val target = root.obj("snapshot") ?: root
        val stopwatchOnly = !requireFull && target.entries.keys == setOf("version", "stopwatch")
        if (!stopwatchOnly && (target.entries["alarms"] !is CJsonValue.Arr ||
                target.entries["timers"] !is CJsonValue.Arr || target.entries["world"] !is CJsonValue.Arr)
        ) return null
        val alarms = target.arr("alarms").map { parseAlarm(it as? CJsonValue.Obj) ?: return null }
        val timers = target.arr("timers").map { parseTimer(it as? CJsonValue.Obj) ?: return null }
        val world = target.arr("world").mapIndexed { idx, elem ->
            parseWorldCity(elem as? CJsonValue.Obj, idx) ?: return null
        }
        if (alarms.distinctBy { it.id }.size != alarms.size || timers.distinctBy { it.id }.size != timers.size ||
            world.distinctBy { it.id }.size != world.size
        ) return null
        val deletedAlarms = target.arr("deletedAlarmIds")
            .mapNotNull { (it as? CJsonValue.Str)?.value?.takeIf(String::isNotBlank) }
        val deletedTimers = target.arr("deletedTimerIds")
            .mapNotNull { (it as? CJsonValue.Str)?.value?.takeIf(String::isNotBlank) }
        val stopwatch = parseStopwatchObj(target.obj("stopwatch"))
        if (stopwatchOnly && stopwatch == null) return null
        return ClockRemoteSnapshot(
            version = target.int("version") ?: 0,
            updatedAtMs = target.long("updatedAtMs") ?: 0L,
            alarms = alarms,
            timers = timers,
            world = world,
            deletedAlarmIds = deletedAlarms,
            deletedTimerIds = deletedTimers,
            stopwatch = stopwatch,
        )
    }

    fun parseStopwatch(json: String?): ClockRemoteStopwatch? =
        parseStopwatchObj(ClockJsonParser.parse(json) as? CJsonValue.Obj)

    fun encodeStopwatch(stopwatch: ClockRemoteStopwatch): String {
        val rev = stopwatch.revision.coerceAtLeast(0)
        val updated = stopwatch.updatedAtMs.coerceAtLeast(0L)
        val normalizedStatus = stopwatch.status.lowercase(Locale.ROOT)
        if (normalizedStatus == "reset") {
            return """{"status":"reset","startedAtMs":null,"accumulatedMs":0,"laps":[],"revision":$rev,"updatedAtMs":$updated}"""
        }
        val normalizedLaps = normalizeWireLaps(stopwatch.laps)
        val lastLapTotal = normalizedLaps.lastOrNull()?.totalMs ?: 0L
        val status = if (normalizedStatus == "running") "running" else "paused"
        val startedAt = if (status == "running") {
            (stopwatch.startedAtMs ?: updated).coerceAtLeast(0L).toString()
        } else {
            "null"
        }
        val accumulated = if (status == "paused") {
            maxOf(stopwatch.accumulatedMs.coerceAtLeast(0L), lastLapTotal)
        } else {
            stopwatch.accumulatedMs.coerceAtLeast(0L)
        }
        return buildString {
            append('{')
            append(""""status":"$status"""")
            append(""","startedAtMs":$startedAt""")
            append(""","accumulatedMs":$accumulated""")
            append(""","laps":[""")
            normalizedLaps.forEachIndexed { idx, lap ->
                if (idx > 0) append(',')
                append("""{"number":${lap.number},"totalMs":${lap.totalMs},"splitMs":${lap.splitMs}}""")
            }
            append(']')
            append(""","revision":$rev""")
            append(""","updatedAtMs":$updated""")
            append('}')
        }
    }

    fun encodeStopwatchSyncBody(
        version: Int,
        stopwatch: ClockRemoteStopwatch,
    ): String = """{"version":$version,"stopwatch":${encodeStopwatch(stopwatch)}}"""

    fun encodeStringSet(values: Set<String>): String {
        if (values.isEmpty()) return "[]"
        return values.sorted().joinToString(prefix = "[", postfix = "]") {
            "\"${BinderJsonCodec.escape(it)}\""
        }
    }

    fun decodeStringSet(raw: String?): Set<String> {
        val arr = ClockJsonParser.parse(raw) as? CJsonValue.Arr ?: return emptySet()
        return arr.items.mapNotNull { (it as? CJsonValue.Str)?.value?.takeIf(String::isNotBlank) }.toSet()
    }

    fun encodeCreateAlarmBody(alarm: AlarmRecord): String = buildString {
        append('{')
        append(""""id":"${BinderJsonCodec.escape(alarm.id)}"""")
        append(""","hour":${alarm.hour.coerceIn(0, 23)}""")
        append(""","minute":${alarm.minute.coerceIn(0, 59)}""")
        append(""","daysMask":${alarm.daysMask and 0x7F}""")
        append(""","label":"${BinderJsonCodec.escape(alarm.label)}"""")
        append(""","sound":"radar"""")
        append(""","vibrate":${alarm.vibrate}""")
        append(""","enabled":${alarm.enabled}""")
        append(""","snoozeMinutes":${alarm.snoozeMinutes.coerceIn(1, 60)}""")
        append('}')
    }

    fun encodeUpdateAlarmBody(alarm: AlarmRecord): String = buildString {
        append('{')
        append(""""hour":${alarm.hour.coerceIn(0, 23)}""")
        append(""","minute":${alarm.minute.coerceIn(0, 59)}""")
        append(""","daysMask":${alarm.daysMask and 0x7F}""")
        append(""","label":"${BinderJsonCodec.escape(alarm.label)}"""")
        append(""","vibrate":${alarm.vibrate}""")
        append(""","enabled":${alarm.enabled}""")
        append(""","snoozeMinutes":${alarm.snoozeMinutes.coerceIn(1, 60)}""")
        append('}')
    }

    fun encodeSnoozeAlarmBody(minutes: Int): String =
        """{"minutes":${minutes.coerceIn(1, 60)}}"""

    fun encodeCreateTimerBody(timer: TimerRecord): String = buildString {
        append('{')
        append(""""id":"${BinderJsonCodec.escape(timer.id)}"""")
        append(""","label":"${BinderJsonCodec.escape(timer.label)}"""")
        append(""","durationMs":${timer.durationMs.coerceAtLeast(1000L)}""")
        append(""","startImmediately":${timer.status == TimerStatus.RUNNING}""")
        append('}')
    }

    fun encodeTimerActionBody(
        action: String,
        addMs: Long? = null,
    ): String = buildString {
        append("""{"action":"${BinderJsonCodec.escape(action)}"""")
        if (addMs != null && addMs > 0L) {
            append(""","addMs":$addMs""")
        }
        append('}')
    }

    fun encodeAddWorldCityBody(city: WorldCityRecord): String =
        """{"id":"${BinderJsonCodec.escape(city.id)}","city":"${BinderJsonCodec.escape(city.city)}","region":"${BinderJsonCodec.escape(city.region)}","timeZone":"${BinderJsonCodec.escape(city.timeZoneId)}"}"""

    fun encodeSyncSnapshotBody(
        version: Int,
        alarms: List<AlarmRecord>,
        timers: List<TimerRecord>,
        worldCities: List<WorldCityRecord>?,
        deletedAlarmIds: Collection<String>,
        deletedTimerIds: Collection<String>,
        alarmRevisions: Map<String, Int>,
        timerRevisions: Map<String, Int>,
        nowMs: Long,
        stopwatch: ClockRemoteStopwatch? = null,
    ): String = buildString {
        append('{')
        append(""""version":$version""")
        append(""","alarms":[""")
        alarms.forEachIndexed { idx, alarm ->
            if (idx > 0) append(',')
            val rev = (alarmRevisions[alarm.id] ?: 1).coerceAtLeast(1)
            val phase = if (alarm.isRinging) "ringing" else "idle"
            val fireAt = if (alarm.enabled && alarm.nextTriggerEpochMs > 0L) alarm.nextTriggerEpochMs.toString() else "null"
            append('{')
            append(""""id":"${BinderJsonCodec.escape(alarm.id)}"""")
            append(""","hour":${alarm.hour.coerceIn(0, 23)}""")
            append(""","minute":${alarm.minute.coerceIn(0, 59)}""")
            append(""","daysMask":${alarm.daysMask and 0x7F}""")
            append(""","label":"${BinderJsonCodec.escape(alarm.label)}"""")
            append(""","sound":"radar"""")
            append(""","vibrate":${alarm.vibrate}""")
            append(""","enabled":${alarm.enabled}""")
            append(""","snoozeMinutes":${alarm.snoozeMinutes.coerceIn(1, 60)}""")
            append(""","phase":"$phase"""")
            append(""","fireAtMs":$fireAt""")
            append(""","snoozeUntilMs":null""")
            append(""","missed":${alarm.missed}""")
            append(""","revision":$rev""")
            append(""","updatedAtMs":${if (alarm.createdAtMs > 0L) maxOf(alarm.createdAtMs, nowMs) else nowMs}""")
            append('}')
        }
        append("]")
        append(""","timers":[""")
        timers.forEachIndexed { idx, timer ->
            if (idx > 0) append(',')
            val rev = (timerRevisions[timer.id] ?: 1).coerceAtLeast(1)
            val wireStatus = when (timer.status) {
                TimerStatus.RUNNING -> "running"
                TimerStatus.PAUSED -> "paused"
                TimerStatus.RINGING -> "ringing"
                TimerStatus.IDLE -> "ready"
            }
            val startedAt = if (timer.status == TimerStatus.RUNNING) {
                (timer.endEpochMs - timer.remainingMs).coerceAtLeast(0L).toString()
            } else {
                "null"
            }
            val endAt = if (timer.status == TimerStatus.RUNNING && timer.endEpochMs > 0L) {
                timer.endEpochMs.toString()
            } else {
                "null"
            }
            val ringAt = if (timer.status == TimerStatus.RINGING) {
                (timer.endEpochMs.takeIf { it > 0L } ?: nowMs).toString()
            } else {
                "null"
            }
            append('{')
            append(""""id":"${BinderJsonCodec.escape(timer.id)}"""")
            append(""","label":"${BinderJsonCodec.escape(timer.label)}"""")
            append(""","durationMs":${timer.durationMs.coerceAtLeast(1000L)}""")
            append(""","remainingMs":${timer.remainingMs.coerceAtLeast(0L)}""")
            append(""","status":"$wireStatus"""")
            append(""","startedAtMs":$startedAt""")
            append(""","endAtMs":$endAt""")
            append(""","ringStartedAtMs":$ringAt""")
            append(""","revision":$rev""")
            append(""","updatedAtMs":${if (timer.createdAtMs > 0L) maxOf(timer.createdAtMs, nowMs) else nowMs}""")
            append('}')
        }
        append("]")
        // Omission preserves the resident list. An empty array explicitly removes all cities.
        if (worldCities != null) {
            append(""","world":[""")
            worldCities.forEachIndexed { idx, city ->
                if (idx > 0) append(',')
                append('{')
                append(""""id":"${BinderJsonCodec.escape(city.id)}"""")
                append(""","city":"${BinderJsonCodec.escape(city.city)}"""")
                append(""","region":"${BinderJsonCodec.escape(city.region)}"""")
                append(""","timeZone":"${BinderJsonCodec.escape(city.timeZoneId)}"""")
                append(""","order":$idx""")
                append('}')
            }
            append("]")
        }
        append(""","deletedAlarmIds":${encodeStringSet(deletedAlarmIds.toSet())}""")
        append(""","deletedTimerIds":${encodeStringSet(deletedTimerIds.toSet())}""")
        if (stopwatch != null) {
            append(""","stopwatch":${encodeStopwatch(stopwatch)}""")
        }
        append('}')
    }

    private fun parseAlarm(obj: CJsonValue.Obj?): ClockRemoteAlarm? {
        if (obj == null) return null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val hour = obj.int("hour")?.takeIf { it in 0..23 } ?: return null
        val minute = obj.int("minute")?.takeIf { it in 0..59 } ?: return null
        return ClockRemoteAlarm(
            id = id,
            hour = hour,
            minute = minute,
            daysMask = (obj.int("daysMask") ?: 0) and 0x7F,
            label = obj.str("label").orEmpty(),
            sound = obj.str("sound") ?: "radar",
            vibrate = obj.bool("vibrate") ?: true,
            enabled = obj.bool("enabled") ?: true,
            snoozeMinutes = (obj.int("snoozeMinutes") ?: 10).coerceIn(1, 60),
            phase = obj.str("phase")?.lowercase(Locale.ROOT) ?: "idle",
            fireAtMs = obj.long("fireAtMs"),
            snoozeUntilMs = obj.long("snoozeUntilMs"),
            missed = obj.bool("missed") ?: false,
            revision = (obj.int("revision") ?: 1).coerceAtLeast(1),
            updatedAtMs = obj.long("updatedAtMs") ?: 0L,
        )
    }

    private fun parseTimer(obj: CJsonValue.Obj?): ClockRemoteTimer? {
        if (obj == null) return null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val durationMs = obj.long("durationMs")?.coerceAtLeast(1000L) ?: return null
        return ClockRemoteTimer(
            id = id,
            label = obj.str("label").orEmpty(),
            durationMs = durationMs,
            remainingMs = (obj.long("remainingMs") ?: durationMs).coerceAtLeast(0L),
            status = obj.str("status")?.lowercase(Locale.ROOT) ?: "ready",
            startedAtMs = obj.long("startedAtMs"),
            endAtMs = obj.long("endAtMs"),
            ringStartedAtMs = obj.long("ringStartedAtMs"),
            revision = (obj.int("revision") ?: 1).coerceAtLeast(1),
            updatedAtMs = obj.long("updatedAtMs") ?: 0L,
        )
    }

    private fun parseWorldCity(obj: CJsonValue.Obj?, fallbackOrder: Int): ClockRemoteWorldCity? {
        if (obj == null) return null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val city = obj.str("city")?.takeIf { it.isNotBlank() } ?: return null
        val timeZone = obj.str("timeZone")?.takeIf { it.isNotBlank() } ?: return null
        return ClockRemoteWorldCity(
            id = id,
            city = city,
            region = obj.str("region").orEmpty(),
            timeZone = timeZone,
            order = obj.int("order") ?: fallbackOrder,
        )
    }

    private fun parseStopwatchObj(obj: CJsonValue.Obj?): ClockRemoteStopwatch? {
        if (obj == null) return null
        val status = obj.str("status")?.lowercase(Locale.ROOT) ?: return null
        if (status != "reset" && status != "running" && status != "paused") return null
        val accumulatedMs = obj.long("accumulatedMs") ?: return null
        val revision = obj.int("revision") ?: return null
        val updatedAtMs = obj.long("updatedAtMs") ?: return null
        if (accumulatedMs < 0L || revision < 0 || updatedAtMs < 0L) return null
        val startedRaw = obj.entries["startedAtMs"]
        val startedAtMs = when (startedRaw) {
            null, CJsonValue.Null -> null
            is CJsonValue.Num -> startedRaw.asLong()?.takeIf { it >= 0L } ?: return null
            else -> return null
        }
        if (status == "running" && startedAtMs == null) return null
        if (status != "running" && startedAtMs != null) return null
        val lapsArr = obj.entries["laps"] as? CJsonValue.Arr ?: return null
        if (lapsArr.items.size > MAX_STOPWATCH_LAPS) return null
        val parsedLaps = ArrayList<ClockRemoteStopwatchLap>(lapsArr.items.size)
        var prevTotal = 0L
        for ((idx, elem) in lapsArr.items.withIndex()) {
            val lapObj = elem as? CJsonValue.Obj ?: return null
            val number = lapObj.int("number") ?: return null
            val totalMs = lapObj.long("totalMs") ?: return null
            val splitMs = lapObj.long("splitMs") ?: return null
            if (number != idx + 1 || totalMs < prevTotal || splitMs < 0L || splitMs != totalMs - prevTotal) {
                return null
            }
            parsedLaps += ClockRemoteStopwatchLap(number = number, totalMs = totalMs, splitMs = splitMs)
            prevTotal = totalMs
        }
        if (status == "reset" && (accumulatedMs != 0L || parsedLaps.isNotEmpty())) return null
        if (status == "paused" && (parsedLaps.lastOrNull()?.totalMs ?: 0L) > accumulatedMs) return null
        return ClockRemoteStopwatch(
            status = status,
            startedAtMs = startedAtMs,
            accumulatedMs = accumulatedMs,
            laps = parsedLaps,
            revision = revision,
            updatedAtMs = updatedAtMs,
        )
    }

    private fun normalizeWireLaps(raw: List<ClockRemoteStopwatchLap>): List<ClockRemoteStopwatchLap> {
        val sorted = raw.sortedBy { it.number }.take(MAX_STOPWATCH_LAPS)
        val out = ArrayList<ClockRemoteStopwatchLap>(sorted.size)
        var prevTotal = 0L
        sorted.forEachIndexed { idx, lap ->
            val total = maxOf(lap.totalMs.coerceAtLeast(0L), prevTotal)
            val split = (total - prevTotal).coerceAtLeast(0L)
            out += ClockRemoteStopwatchLap(number = idx + 1, totalMs = total, splitMs = split)
            prevTotal = total
        }
        return out
    }
}

class ClockAgentClient(
    private val probe: BinderBrokerProbe,
) {
    val isLive: Boolean
        get() = probe.isConnected

    suspend fun fetchSnapshot(): ClockRemoteSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("clk-get"),
                method = "GET",
                path = ClockApiRoutes.BASE,
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return ClockJsonCodec.parseSnapshot(resp.bodyJson, requireFull = true)
    }

    suspend fun syncSnapshot(bodyJson: String): ClockRemoteSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("clk-put"),
                method = "PUT",
                path = ClockApiRoutes.BASE,
                bodyJson = bodyJson,
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return ClockJsonCodec.parseSnapshot(resp.bodyJson, requireFull = true)
    }

    suspend fun syncStopwatch(
        version: Int,
        stopwatch: ClockRemoteStopwatch,
    ): ClockRemoteSnapshot? = syncSnapshot(ClockJsonCodec.encodeStopwatchSyncBody(version, stopwatch))

    suspend fun createAlarm(alarm: AlarmRecord): ClockRemoteSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("clk-alm-add"),
                method = "POST",
                path = ClockApiRoutes.ALARMS,
                bodyJson = ClockJsonCodec.encodeCreateAlarmBody(alarm),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return ClockJsonCodec.parseSnapshot(resp.bodyJson, requireFull = true)
    }

    suspend fun updateAlarm(alarm: AlarmRecord): ClockRemoteSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("clk-alm-upd"),
                method = "PATCH",
                path = ClockApiRoutes.alarm(alarm.id),
                bodyJson = ClockJsonCodec.encodeUpdateAlarmBody(alarm),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return ClockJsonCodec.parseSnapshot(resp.bodyJson, requireFull = true)
    }

    suspend fun deleteAlarm(alarmId: String): ClockRemoteSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("clk-alm-del"),
                method = "DELETE",
                path = ClockApiRoutes.alarm(alarmId),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return ClockJsonCodec.parseSnapshot(resp.bodyJson, requireFull = true)
    }

    suspend fun snoozeAlarm(alarmId: String, minutes: Int): ClockRemoteSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("clk-alm-snz"),
                method = "POST",
                path = ClockApiRoutes.alarmSnooze(alarmId),
                bodyJson = ClockJsonCodec.encodeSnoozeAlarmBody(minutes),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return ClockJsonCodec.parseSnapshot(resp.bodyJson, requireFull = true)
    }

    suspend fun dismissAlarm(alarmId: String): ClockRemoteSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("clk-alm-dis"),
                method = "POST",
                path = ClockApiRoutes.alarmDismiss(alarmId),
                bodyJson = "{}",
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return ClockJsonCodec.parseSnapshot(resp.bodyJson, requireFull = true)
    }

    suspend fun createTimer(timer: TimerRecord): ClockRemoteSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("clk-tmr-add"),
                method = "POST",
                path = ClockApiRoutes.TIMERS,
                bodyJson = ClockJsonCodec.encodeCreateTimerBody(timer),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return ClockJsonCodec.parseSnapshot(resp.bodyJson, requireFull = true)
    }

    suspend fun updateTimer(
        timerId: String,
        action: String,
        addMs: Long? = null,
    ): ClockRemoteSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("clk-tmr-upd"),
                method = "PATCH",
                path = ClockApiRoutes.timer(timerId),
                bodyJson = ClockJsonCodec.encodeTimerActionBody(action, addMs),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return ClockJsonCodec.parseSnapshot(resp.bodyJson, requireFull = true)
    }

    suspend fun deleteTimer(timerId: String): ClockRemoteSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("clk-tmr-del"),
                method = "DELETE",
                path = ClockApiRoutes.timer(timerId),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return ClockJsonCodec.parseSnapshot(resp.bodyJson, requireFull = true)
    }

    suspend fun addWorldCity(city: WorldCityRecord): ClockRemoteSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("clk-wld-add"),
                method = "POST",
                path = ClockApiRoutes.WORLD,
                bodyJson = ClockJsonCodec.encodeAddWorldCityBody(city),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return ClockJsonCodec.parseSnapshot(resp.bodyJson, requireFull = true)
    }

    suspend fun removeWorldCity(cityId: String): ClockRemoteSnapshot? {
        if (!probe.isConnected) return null
        val resp = probe.request(
            BrokerRequestFrame(
                callId = nextId("clk-wld-del"),
                method = "DELETE",
                path = ClockApiRoutes.worldCity(cityId),
            ),
        ) ?: return null
        if (!resp.isSuccess) return null
        return ClockJsonCodec.parseSnapshot(resp.bodyJson, requireFull = true)
    }

    private fun nextId(prefix: String): String = "$prefix-${UUID.randomUUID().toString().take(8)}"
}
